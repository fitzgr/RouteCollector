#!/usr/bin/env python3
"""Drive Buddy -> comma 4 shadow receiver. No vehicle control of any kind.

Portable Python 3 standard-library HTTP service intended for parked/bench
testing on a laptop first, and later as a *separate* process on comma hardware.
Nothing in this module imports openpilot or accesses CAN, throttle, brakes,
steering, panda or vehicle control interfaces.
"""
import argparse
import hmac
import json
import os
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

MAX_BODY_BYTES = 4096
FIXED_OFFSET_KPH = 8


def validate(payload, now_ms=None):
    now_ms = int(time.time() * 1000) if now_ms is None else now_ms
    if not isinstance(payload, dict):
        raise ValueError("JSON object required")
    if payload.get("schema") != "drivebuddy.speed_advisory.v2":
        raise ValueError("unsupported schema; v2 is required")
    if payload.get("mode") != "shadow_only":
        raise ValueError("only shadow_only mode is supported")
    posted = payload.get("postedSpeedKph")
    target = payload.get("targetSpeedKph")
    offset = payload.get("offsetKph")
    for key, value in (("postedSpeedKph", posted), ("targetSpeedKph", target), ("offsetKph", offset)):
        if isinstance(value, bool) or not isinstance(value, int):
            raise ValueError(f"{key} must be an integer")
    if not 20 <= posted <= 130:
        raise ValueError("postedSpeedKph must be in 20..130")
    if offset != FIXED_OFFSET_KPH or target != posted + offset:
        raise ValueError("target must equal posted limit + 8 km/h")
    timestamp = payload.get("timestampMs")
    if isinstance(timestamp, bool) or not isinstance(timestamp, int) or abs(now_ms - timestamp) > 10_000:
        raise ValueError("timestampMs must be within 10 seconds of receiver clock")
    if payload.get("source") not in ("collected", "manual_test"):
        raise ValueError("only collected markers or manual connection tests are accepted")
    drive_id = payload.get("driveId")
    if not isinstance(drive_id, str) or not drive_id or len(drive_id) > 128:
        raise ValueError("driveId must be a nonempty string of at most 128 characters")
    return {
        "accepted": True,
        "appliedToVehicle": False,
        "mode": "shadow_only",
        "postedSpeedKph": posted,
        "offsetKph": FIXED_OFFSET_KPH,
        "targetSpeedKph": target,
    }


def validate_cruise_preview(payload, now_ms=None):
    now_ms = int(time.time() * 1000) if now_ms is None else now_ms
    if (not isinstance(payload, dict)
            or set(payload) != {"schema", "mode", "appliedToVehicle", "requestId", "deltaKph", "timestampMs"}
            or payload["schema"] != "drivebuddy.cruise_preview.v1"
            or payload["mode"] != "shadow_only" or payload["appliedToVehicle"] is not False):
        raise ValueError("display-only cruise preview required")
    delta = payload["deltaKph"]
    if type(delta) is not int or delta not in (-1, 1):
        raise ValueError("deltaKph must be -1 or 1")
    stamp = payload["timestampMs"]
    if type(stamp) is not int or abs(now_ms - stamp) > 10_000:
        raise ValueError("timestampMs must be within 10 seconds of receiver clock")
    request_id = payload["requestId"]
    if not isinstance(request_id, str) or len(request_id) != 36 or str(uuid.UUID(request_id)) != request_id:
        raise ValueError("canonical UUID requestId required")
    return {
        "schema": "drivebuddy.cruise_preview_ack.v1",
        "mode": "shadow_only",
        "appliedToVehicle": False,
        "accepted": True,
        "requestId": request_id,
        "deltaKph": delta,
    }


def make_handler(token, log_path, blindspot_provider=None, sign_provider=None):
    lock = threading.Lock()
    last_message = {"record": None, "preview": None}

    class Handler(BaseHTTPRequestHandler):
        def authorized(self):
            supplied = self.headers.get("X-DriveBuddy-Token", "")
            return bool(token) and hmac.compare_digest(supplied, token)

        def do_GET(self):
            if self.path not in ("/v1/status", "/v1/blindspots", "/v1/sign-suggestions"):
                return self.respond(404, {"error": "unknown path", "appliedToVehicle": False})
            if not self.authorized():
                return self.respond(401, {"error": "unauthorized", "appliedToVehicle": False})
            if self.path == "/v1/sign-suggestions":
                # A provider is injected only by an integration that has real camera reports.
                reports = sign_provider() if sign_provider is not None else None
                return self.respond(200, {
                    "schema": "drivebuddy.sign_suggestions.v1",
                    "mode": "shadow_only",
                    "appliedToVehicle": False,
                    "available": reports is not None,
                    "source": "openpilot.camera" if reports is not None else "unavailable",
                    "suggestions": reports[:32] if reports is not None else [],
                })
            if self.path == "/v1/blindspots":
                snapshot = blindspot_provider() if blindspot_provider is not None else None
                if not snapshot or not snapshot.get("available"):
                    snapshot = {
                        "schema": "drivebuddy.blindspot_status.v1",
                        "mode": "shadow_only",
                        "source": "unavailable",
                        "appliedToVehicle": False,
                        "available": False,
                        "leftBlindspot": None,
                        "rightBlindspot": None,
                        "capturedAtMs": None,
                    }
                # Never interpret unverified or stale sensor data as a clear lane.
                stamp = snapshot.get("capturedAtMs")
                valid = (
                    snapshot.get("schema") == "drivebuddy.blindspot_status.v1"
                    and snapshot.get("mode") == "shadow_only"
                    and snapshot.get("source") == "openpilot.carState"
                    and snapshot.get("appliedToVehicle") is False
                    and snapshot.get("available") is True
                    and type(snapshot.get("leftBlindspot")) is bool
                    and type(snapshot.get("rightBlindspot")) is bool
                    and type(stamp) is int
                    and abs(int(time.time() * 1000) - stamp) < 2500
                )
                if not valid:
                    snapshot = {
                        "schema": "drivebuddy.blindspot_status.v1",
                        "mode": "shadow_only",
                        "source": "unavailable",
                        "appliedToVehicle": False,
                        "available": False,
                        "leftBlindspot": None,
                        "rightBlindspot": None,
                        "capturedAtMs": None,
                    }
                return self.respond(200, snapshot)
            with lock:
                record = last_message["record"]
                preview = last_message["preview"]
            self.respond(200, {
                "mode": "shadow_only",
                "appliedToVehicle": False,
                "lastReceived": record,
                "lastCruisePreview": preview,
            })

        def do_POST(self):
            if self.path not in ("/v1/advisory", "/v1/cruise-preview"):
                return self.respond(404, {"error": "unknown path", "appliedToVehicle": False})
            if not self.authorized():
                return self.respond(401, {"error": "unauthorized", "appliedToVehicle": False})
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= MAX_BODY_BYTES:
                    raise ValueError("body size invalid")
                payload = json.loads(self.rfile.read(length))
                if self.path == "/v1/cruise-preview":
                    result = validate_cruise_preview(payload)
                    with lock:
                        last_message["preview"] = result
                    print(f"DISPLAY ONLY cruise preview: {result['deltaKph']:+d} km/h", flush=True)
                    return self.respond(200, result)
                result = validate(payload)
                record = {
                    "receivedAtMs": int(time.time() * 1000),
                    "advisory": payload,
                    "result": result,
                }
                # Lock prevents concurrent requests from mixing log entries.
                with lock:
                    with Path(log_path).open("a", encoding="utf-8") as out:
                        out.write(json.dumps(record, separators=(",", ":")) + "\n")
                    last_message["record"] = record
            except (ValueError, TypeError, UnicodeDecodeError, json.JSONDecodeError) as ex:
                return self.respond(400, {"error": str(ex), "appliedToVehicle": False})
            except OSError:
                return self.respond(500, {"error": "unable to write advisory log", "appliedToVehicle": False})
            print(json.dumps(record, separators=(",", ":")), flush=True)
            return self.respond(200, result)

        def respond(self, status, body):
            data = json.dumps(body).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, fmt, *args):
            pass

    return Handler


def main():
    parser = argparse.ArgumentParser(description="No-control Drive Buddy shadow receiver")
    parser.add_argument("--host", default="127.0.0.1",
                        help="Use a private trusted LAN interface only for phone testing")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--log", default="shadow-advisories.jsonl")
    parser.add_argument("--comma-carstate", action="store_true",
                        help="Read carState from installed openpilot, read-only; off by default")
    args = parser.parse_args()
    token = os.environ.get("DRIVEBUDDY_SHADOW_TOKEN", "")
    if len(token) < 16:
        parser.error("DRIVEBUDDY_SHADOW_TOKEN must be >=16 characters")
    reader = None
    if args.comma_carstate:
        from comma_carstate_reader import CommaCarStateReader
        reader = CommaCarStateReader()
        reader.start()
    server = ThreadingHTTPServer(
        (args.host, args.port), make_handler(token, args.log, reader.snapshot if reader else None)
    )
    print(f"SHADOW ONLY: http://{args.host}:{args.port}/v1/advisory", flush=True)
    print("No cruise, CAN, acceleration, braking or steering functions", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        if reader:
            reader.stop()


if __name__ == "__main__":
    main()
