package com.grant.routecollector.integration

import org.json.JSONObject

enum class BlindspotSignal(val field: String, val label: String, val enableField: String) {
    LEFT_ADJACENT("leftAdjacent", "Left adjacent", "bsmAdjacentEnabled"),
    LEFT_APPROACHING("leftApproaching", "Left approaching", "bsmApproachingEnabled"),
    RIGHT_ADJACENT("rightAdjacent", "Right adjacent", "bsmAdjacentEnabled"),
    RIGHT_APPROACHING("rightApproaching", "Right approaching", "bsmApproachingEnabled"),
}

enum class BlindspotReading(val label: String) {
    DETECTED("Detected"), CLEAR("Not detected"), UNAVAILABLE("Unavailable"),
}

internal data class BlindspotIndicators(
    private val readings: Map<BlindspotSignal, BlindspotReading> = emptyMap(),
) {
    operator fun get(signal: BlindspotSignal) = readings[signal] ?: BlindspotReading.UNAVAILABLE

    companion object {
        fun test(selected: Set<BlindspotSignal>) = BlindspotIndicators(
            BlindspotSignal.entries.associateWith {
                if (it in selected) BlindspotReading.DETECTED else BlindspotReading.CLEAR
            }
        )
    }
}

@ConsistentCopyVisibility
data class ToyotaBsmSample internal constructor(
    val capturedAtMs: Long,
    private val readings: Map<BlindspotSignal, BlindspotReading>,
) {
    internal fun indicators(nowMs: Long): BlindspotIndicators =
        if (capturedAtMs in (nowMs - MAX_AGE_MS)..(nowMs + MAX_AGE_MS)) {
            BlindspotIndicators(readings)
        } else {
            BlindspotIndicators()
        }

    companion object {
        internal const val MAX_AGE_MS = 2000L

        internal fun parse(signals: JSONObject): ToyotaBsmSample? {
            val capturedAtMs = when (val timestamp = signals.opt("bsmCapturedAtMs")) {
                is Long -> timestamp
                is Int -> timestamp.toLong()
                else -> return null
            }
            if (capturedAtMs <= 0) return null
            val readings = BlindspotSignal.entries.associateWith { signal ->
                when (signals.opt(signal.field)) {
                    true -> BlindspotReading.DETECTED
                    false -> if (signals.opt(signal.enableField) == true &&
                        signals.opt("bsmDetectionActive") == true
                    ) BlindspotReading.CLEAR else BlindspotReading.UNAVAILABLE
                    else -> BlindspotReading.UNAVAILABLE
                }
            }
            return ToyotaBsmSample(capturedAtMs, readings)
        }
    }
}
