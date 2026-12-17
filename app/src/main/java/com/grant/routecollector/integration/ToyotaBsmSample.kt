package com.grant.routecollector.integration

import org.json.JSONObject

enum class BlindspotSignal(val field: String, val label: String, val enableField: String?) {
    LEFT_ADJACENT("leftAdjacent", "Left adjacent", "bsmAdjacentEnabled"),
    LEFT_BLINDSPOT("leftBlindspot", "Left blind spot (combined)", null),
    LEFT_APPROACHING("leftApproaching", "Left approaching", "bsmApproachingEnabled"),
    RIGHT_ADJACENT("rightAdjacent", "Right adjacent", "bsmAdjacentEnabled"),
    RIGHT_BLINDSPOT("rightBlindspot", "Right blind spot (combined)", null),
    RIGHT_APPROACHING("rightApproaching", "Right approaching", "bsmApproachingEnabled"),
}

enum class BlindspotReading(val label: String) {
    DETECTED("Detected"), MONITORING("Monitoring (no detection reported)"), UNAVAILABLE("Unavailable"),
}

internal data class BlindspotIndicators(
    private val readings: Map<BlindspotSignal, BlindspotReading> = emptyMap(),
) {
    operator fun get(signal: BlindspotSignal) = readings[signal] ?: BlindspotReading.UNAVAILABLE

    companion object {
        fun test(selected: Set<BlindspotSignal>) = BlindspotIndicators(
            BlindspotSignal.entries.associateWith {
                if (it in selected) BlindspotReading.DETECTED else BlindspotReading.MONITORING
            }
        )
    }
}

@ConsistentCopyVisibility
data class ToyotaBsmSample internal constructor(
    val carStateCapturedAtMs: Long,
    val radarCapturedAtMs: Long?,
    private val readings: Map<BlindspotSignal, BlindspotReading>,
) {
    internal fun indicators(nowMs: Long): BlindspotIndicators {
        val carFresh = carStateCapturedAtMs in (nowMs - CAR_STATE_MAX_AGE_MS)..(nowMs + CAR_STATE_MAX_AGE_MS)
        val radarFresh = radarCapturedAtMs?.let {
            it in (nowMs - MAX_AGE_MS)..(nowMs + MAX_AGE_MS)
        } == true
        return BlindspotIndicators(readings.filterKeys {
            carFresh && (it.enableField == null || radarFresh)
        })
    }

    companion object {
        internal const val MAX_AGE_MS = 2000L
        internal const val CAR_STATE_MAX_AGE_MS = 2500L

        internal fun parse(carStateCapturedAtMs: Long, signals: JSONObject): ToyotaBsmSample {
            val capturedAtMs = when (val timestamp = signals.opt("bsmCapturedAtMs")) {
                is Long -> timestamp
                is Int -> timestamp.toLong()
                else -> null
            }?.takeIf { it > 0 }
            val readings = BlindspotSignal.entries.associateWith { signal ->
                when (signals.opt(signal.field)) {
                    true -> BlindspotReading.DETECTED
                    // A valid enabled radar frame with no reported detection means we are
                    // receiving it, even at low speed. It never confirms an empty lane.
                    false -> if (signal.enableField == null ||
                        (signals.opt(signal.enableField) == true && signals.opt("bsmDetectionActive") is Boolean)
                    ) BlindspotReading.MONITORING else BlindspotReading.UNAVAILABLE
                    else -> BlindspotReading.UNAVAILABLE
                }
            }
            return ToyotaBsmSample(carStateCapturedAtMs, capturedAtMs, readings)
        }
    }
}
