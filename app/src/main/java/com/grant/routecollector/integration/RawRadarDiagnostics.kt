package com.grant.routecollector.integration

import org.json.JSONObject

/** Temporary read-only diagnostic: raw booleans, never a lane-clear decision. */
data class RawRadarDiagnostics internal constructor(
    val carStateCapturedAtMs: Long,
    val radarCapturedAtMs: Long?,
    private val values: Map<String, Boolean>,
) {
    private fun fresh(stamp: Long?, nowMs: Long, maxAge: Long): Boolean =
        stamp != null && stamp > 0 && stamp in (nowMs - maxAge)..(nowMs + maxAge)

    internal fun freshRadarTimestamp(nowMs: Long): Long? =
        radarCapturedAtMs?.takeIf {
            fresh(carStateCapturedAtMs, nowMs, 2500L) &&
                fresh(it, nowMs, ToyotaBsmSample.MAX_AGE_MS)
        }

    internal fun value(field: String, nowMs: Long): Boolean? {
        if (!fresh(carStateCapturedAtMs, nowMs, 2500L)) return null
        val isCarState = field == "leftBlindspot" || field == "rightBlindspot"
        if (!isCarState && freshRadarTimestamp(nowMs) == null) return null
        return values[field]
    }

    /** Observe the received timestamps without making stale booleans eligible for the bars. */
    internal fun diagnosticReason(nowMs: Long): String {
        val carAge = nowMs - carStateCapturedAtMs
        val radarAge = radarCapturedAtMs?.let { nowMs - it }
        return when {
            carAge < -2500L -> "Car state timestamp ahead of phone"
            carAge > 2500L -> "Car state expired"
            radarAge == null -> "Radar timestamp missing/invalid"
            radarAge < -ToyotaBsmSample.MAX_AGE_MS -> "Radar timestamp ahead of phone"
            radarAge > ToyotaBsmSample.MAX_AGE_MS -> "Radar timestamp expired"
            else -> "Radar timestamp current"
        }
    }

    internal fun rawDiagnosticValues(): String = fields.joinToString(", ") { field ->
        "$field=${values[field] ?: "missing"}"
    }

    internal fun displayFrame(nowMs: Long): RadarDisplayFrame = RadarDisplayFrame(
        readings = BlindspotSignal.entries.associateWith { value(it.field, nowMs) },
        radarTimestamp = freshRadarTimestamp(nowMs),
        detectionActive = value("bsmDetectionActive", nowMs),
    )

    companion object {
        private val fields = listOf(
            "leftAdjacent", "rightAdjacent", "leftApproaching", "rightApproaching",
            "leftBlindspot", "rightBlindspot", "bsmDetectionActive",
        )

        internal fun parse(carStateTimestamp: Long, signals: JSONObject): RawRadarDiagnostics {
            val radarTimestamp = when (val stamp = signals.opt("bsmCapturedAtMs")) {
                is Int -> stamp.toLong()
                is Long -> stamp
                else -> null
            }?.takeIf { it > 0 }
            return RawRadarDiagnostics(carStateTimestamp, radarTimestamp,
                fields.mapNotNull { field ->
                    (signals.opt(field) as? Boolean)?.let { field to it }
                }.toMap())
        }
    }
}

/** A single immutable frame shared by the main-screen bars and the debug table. */
internal data class RadarDisplayFrame(
    private val readings: Map<BlindspotSignal, Boolean?> = emptyMap(),
    val radarTimestamp: Long? = null,
    val detectionActive: Boolean? = null,
) {
    operator fun get(signal: BlindspotSignal): Boolean? = readings[signal]

    val indicators: BlindspotIndicators
        get() = BlindspotIndicators(BlindspotSignal.entries.associateWith { signal ->
            when (get(signal)) {
                true -> BlindspotReading.DETECTED
                false -> BlindspotReading.MONITORING
                null -> BlindspotReading.UNAVAILABLE
            }
        })
}
