"""Subscribe to allowlisted openpilot scalars for the shadow receiver."""
import threading
import time


FIELDS = {
    "carState": ("vEgo", "aEgo", "steeringAngleDeg"),
    "controlsState": ("enabled", "active"),
}


class CommaTelemetryReader:
    def __init__(self, streams):
        self._streams = tuple(streams)
        self._samples = {}
        self._lock = threading.Lock()
        self._stopped = threading.Event()
        self._threads = [
            threading.Thread(target=self._read, args=(stream,), daemon=True,
                             name=f"comma-telemetry-{stream}")
            for stream in self._streams
        ]

    def _read(self, stream):
        from openpilot.cereal import messaging

        # Each subscriber is independent so missing services cannot delay carState.
        subscriber = messaging.SubMaster([stream])
        while not self._stopped.is_set():
            try:
                subscriber.update(500)
                with self._lock:
                    if not (subscriber.alive[stream] and subscriber.valid[stream]):
                        self._samples.pop(stream, None)
                    elif subscriber.updated[stream]:
                        state = subscriber[stream]
                        values = {name: getattr(state, name) for name in FIELDS[stream]}
                        self._samples[stream] = (int(time.time() * 1000), values, time.monotonic())
            except Exception:
                with self._lock:
                    self._samples.pop(stream, None)
                self._stopped.wait(0.25)

    def snapshot(self, stream):
        with self._lock:
            sample = self._samples.get(stream)
            if sample is None:
                return None
            stamp, values, captured = sample
            if time.monotonic() - captured > 2.0:
                return None
            return stamp, values

    def start(self):
        for thread in self._threads:
            thread.start()

    def stop(self):
        self._stopped.set()
        for thread in self._threads:
            thread.join(timeout=2)
