# DriveBuddy → comma: shadow-only integration prototype

**Status: prototype only. No vehicle-control integration.** The Python listener is a development-machine simulator, **not** a service installed on stock openpilot. No files here issue commands to Toyota, comma, OBD, CAN, throttle or braking systems.

The DriveBuddy Android app is `fitzgr/RouteCollector`, package `com.grant.routecollector`. In its live tracking service, `TrackingState.currentPostedSpeed` provides the active limit, `TrackingState.currentSpeedIsCollected` distinguishes captured markers from OSM speed data, and `TrackingState.activeDriveId` identifies the drive. `speed` marks a zone beginning; `speed_advance` is a warning and must **not** be treated as a new active posted speed.

## What is included

- Versioned **advisory-only** JSON, `drivebuddy.speed_advisory.v1`.
- A Kotlin `DriveBuddyShadowClient`, connected through a **debug-only, default-off Settings toggle** to the existing DriveBuddy active posted-speed state. Release builds cannot run this bridge.
- A token-protected Python HTTP test receiver with input validation and JSONL logs. Every acknowledgement has `appliedToVehicle=false`.
- A sample producer and validation tests.

## Protocol

POST `/v1/advisory` with HTTP header `X-DriveBuddy-Token: <shared-secret>` and JSON:

```json
{
  "schema": "drivebuddy.speed_advisory.v1",
  "mode": "shadow_only",
  "timestampMs": 1794864000000,
  "targetSpeedKph": 60,
  "source": "collected",
  "driveId": "12345"
}
```

`timestampMs` is UTC Unix milliseconds. A live sender uses `System.currentTimeMillis()`; the receiver rejects requests more than 10 seconds from its clock. Speed is integer km/h. `source` is `collected`, `osm`, or `manual_test` (the last only for sample sender).

## Run locally (no comma required)

```bash
export DRIVEBUDDY_SHADOW_TOKEN='choose-a-long-random-value'
python3 receiver.py --host 127.0.0.1 --port 8765
# From another terminal, with the same token:
python3 send_sample.py
python3 -m unittest discover -s tests -v
```

For Android → development laptop testing on a **trusted Wi-Fi LAN only**, bind the receiver to a reachable interface (`--host 0.0.0.0`). In the **debug build** of DriveBuddy, open **Settings → Comma bridge — SHADOW TEST ONLY**, enter `http://<laptop-lan-ip>:8765/v1/advisory` and the same token as on the laptop. Then use **Test connection (no car control)**; the receiver should log `source=manual_test` and `appliedToVehicle=false`. If it succeeds, optionally enable **Send live shadow advisories** while using DriveBuddy normally. The listener only logs effective collected/OSM speed changes; an advance sign does not change the target.

**Security:** Do **not** expose this unencrypted test service to the internet. The app's `app/src/debug/AndroidManifest.xml` permits cleartext only in debug builds; release builds retain Android defaults. The shared secret is saved in app preferences; treat it as a throwaway test secret, not a reusable password. On a shared or untrusted network, instead use a properly authenticated HTTPS test endpoint.

## Next milestones and gates

1. **Implemented:** default-off debug settings, live posted-speed observation, and a manual connection test. No production service or comma installation changes.
2. **Not yet verified on hardware:** Android-to-laptop delivery, logs, duplicate suppression and timing with recorded routes. Also validate Kotlin compilation with the PR-only Android build.
3. Independently verify the exact Canadian 2024 RAV4 Trail fingerprint, comma hardware, supported longitudinal-control branch and safety-feature interactions using the official compatibility list and parked/bench testing. RAV4 2023–25 lists experimental longitudinal capability in non-release branches such as `nightly-dev`; this is **not** a supported Android speed-command API.
4. Any eventual openpilot control architecture needs a separate design, safety review, and controlled test process. The current code has no such path. Never test unvalidated autonomous acceleration or braking on public roads.

GPS/OSM road speeds may be wrong, stale or directionally mismatched. A speed advance sign is not a new effective limit. There is no evidence from this prototype that the **Toyota factory cruise set-speed** can be changed electronically; openpilot commanding longitudinal motion is a distinct capability.

### Live Vehicle Telemetry

In the Android debug build, open **Settings → Live Vehicle Telemetry** after
entering the Comma receiver advisory URL and token. The screen makes read-only
requests while it is open and the app is in the foreground. It samples twice
per second when the receiver is responding, retains up to 120 snapshots in
memory, and supports pausing and filtering by signal name or value.

Android sends GET /v1/telemetry on the configured receiver with the existing
X-DriveBuddy-Token header. A compatible receiver returns a JSON object with
capturedAtMs (Unix milliseconds) and scalar readings under signals. The app
also accepts scalar readings at the top level. For example:

```json
{"available":true,"capturedAtMs":1796659200000,"signals":{"speedKph":42,"leftBlindspot":false}}
```

Receivers can return {"available":false} when readings are unavailable. Older
receivers may return HTTP 404. The app reports these conditions and backs off
automatically. Snapshots outside a 2.5-second freshness window are marked stale.

## Android display protocol

The Android app derives the paths below from its configured /v1/advisory URL and
sends X-DriveBuddy-Token on every request. Use HTTPS or a private test LAN.
Responses are JSON with Cache-Control: no-store. The Android preview and reads
do not follow redirects. The v2 speed advisory and its existing manual
60-to-68 km/h connection test remain on /v1/advisory.

### POST /v1/cruise-preview

Example request:

```json
{"schema":"drivebuddy.cruise_preview.v1","mode":"shadow_only","appliedToVehicle":false,"requestId":"63d68355-3c36-4b9c-b60b-666e081b3a08","deltaKph":-1,"timestampMs":1796706000000}
```

Use a canonical UUID, a signed JSON integer of +1 or -1, and a Unix epoch
timestamp in milliseconds within 10 seconds of receiver time. Reject other
fields or values. A valid request updates a test display or logs the signed
delta for an operator. The endpoint has no cruise setpoint, accumulation,
control callbacks, CAN writes, or openpilot command publication. A retry of
the same request may show the same delta again and has no cumulative effect.

```json
{"schema":"drivebuddy.cruise_preview_ack.v1","mode":"shadow_only","appliedToVehicle":false,"accepted":true,"requestId":"63d68355-3c36-4b9c-b60b-666e081b3a08","deltaKph":-1}
```

Return 200 with the exact request ID and delta, 400 for invalid input, and
401 for missing or invalid authentication. The reference receiver prints
the delta and exposes the last acknowledgement in authenticated /v1/status.

### GET /v1/telemetry

The sibling openpilot bridge already provides drivebuddy.vehicle_telemetry.v1.
For the CAR badge, Android requires source openpilot.carState, mode shadow_only,
available true, appliedToVehicle false, an integer capturedAtMs within 2.5
seconds of the phone clock, and numeric signals.vEgo in metres per second.
Android converts vEgo to km/h and labels the fallback GPS. GPS positions and
the engine route monitor continue to use their existing inputs.

### GET /v1/sign-suggestions

Example contract fixture for a hypothetical detector report:

```json
{"schema":"drivebuddy.sign_suggestions.v1","mode":"shadow_only","appliedToVehicle":false,"available":true,"source":"openpilot.camera","suggestions":[{"id":"sign_01","capturedAtMs":1796706000000,"speedKph":60,"kind":"advance","confidence":0.94,"latitude":43.65,"longitude":-79.38,"bearing":90}]}
```

The producer should keep IDs stable across frames and unique across sessions.
IDs use 1–64 ASCII letters, digits, underscores or hyphens. Supply sign
coordinates in decimal degrees and the approached heading as an integer in
0–359 degrees. Send a bounded list of at most 32 recent detections. Android
accepts limits of 20–130 km/h, confidence of at least 0.80, and captures up
to 60 seconds old or 2.5 seconds ahead of its clock. Supported kinds are
zone_begins and advance. Android defers review until fresh speed data
indicates a stop. It suppresses duplicate IDs and nearby matching readings
with a similar heading during the process lifetime. Confirmed IDs are saved
with the map marker for idempotent insertion. Confirmed advance signs use
the existing speed_advance marker type. Dismissed or unconfirmed reports
create no marker.

Without a producer, respond with available false, source unavailable and
an empty suggestions array. The bench receiver has an injectable provider
and defaults to unavailable. The inspected sibling bridge still needs the
preview and suggestion routes. A Comma camera detector, geolocation and
classification validation, and an on-device integration run are pending.
