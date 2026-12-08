# Camera speed-sign suggestions — Android integration specification

Status: specification only; **not an implemented Android feature**. Companion Comma contract: `drivebuddy.sign_detections.v1`.

## Ingestion
- Poll authenticated read-only `GET /v1/sign-detections` only when the user enables experimental suggestions.
- Validate schema, shadow_only, appliedToVehicle=false, confidence threshold, supported type/speed, timestamp freshness, and unique ID. Treat `available:false` and disconnect as no detection; never fabricate signs from GPS speed or map data.
- Deduplicate successive frames of the same sign by stable ID and spatial/heading proximity; do not repeatedly interrupt the driver.

## Suggested marker lifecycle
1. Receive `speed_limit` or `speed_limit_ahead` plus confidence, time, bearing and GPS evidence.
2. Show a **pending** marker on the map at an estimated sign location only when sufficiently grounded. Otherwise use an observation marker at the car's GPS point, clearly labelled as approximate.
3. Present large Confirm / Correct / Dismiss controls; defer interaction until parked or a safe stop. No modal blocking map/navigation while driving.
4. Confirm maps to existing `speed` (Zone begins) or `speed_advance` (Advance sign), retaining travel direction. Correct permits speed and position editing.
5. Persist confirmed road facts; keep pending suggestions separate from authoritative collected limits. Dismissed detections must not reappear on every frame.

## Acceptance tests
- Sign detection 80 => pending MAXIMUM 80, no active-limit change before confirmation.
- 80 AHEAD => pending advance sign; confirmation does not activate the new posted limit.
- Missing/stale GPS => no invented sign position.
- Duplicate frames => one suggestion.
- Low confidence, stale event, invalid value, missing token => no suggestion.
- Disconnect and telemetry dropout => no false sign or route-stop.
- Confirmed markers remain visible when panning backwards.
- No vehicle-control commands; existing manual collection continues to work.
