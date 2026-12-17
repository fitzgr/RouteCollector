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
