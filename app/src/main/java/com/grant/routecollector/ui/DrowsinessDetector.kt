package com.grant.routecollector.ui

import com.grant.routecollector.integration.DriveBuddyShadowClient.TelemetrySnapshot
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs

// Round only displayed fractional model values. Preserve frame identifiers and raw samples.
internal fun formatDriverValue(field: String, value: String): String {
    if (field == "frameId" || field.endsWith("Id") || !value.contains('.') && !value.contains('e', true)) return value
    return runCatching {
        BigDecimal(value).round(MathContext(3, RoundingMode.HALF_UP)).stripTrailingZeros().toPlainString()
    }.getOrDefault(value)
}

internal const val DROWSINESS_WARNING = "Possible drowsiness detected. Pull over safely."
internal const val CLOSURE_THRESHOLD_MS = 1200L
private const val MAX_SAMPLE_GAP_MS = 650L

internal fun freshDriverSample(sample: TelemetrySnapshot?, now: Long): Boolean =
    sample != null && sample.capturedAtMs in (now - 1000L)..(now + 2500L)

// Park gear is not exported by every receiver. Require a positive manual Park/brake
// confirmation in the UI plus fresh, independent standstill and disabled controls.
internal fun canRunParkedTest(car: TelemetrySnapshot?, controls: TelemetrySnapshot?, speedKph: Float?, now: Long): Boolean {
    if (!freshDriverSample(car, now) || !freshDriverSample(controls, now)) return false
    val f = car!!.fields
    val speed = f["vEgo"]?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return false
    if (speedKph != null && (!speedKph.isFinite() || abs(speedKph) > 1f)) return false
    val gear = f["gearShifter"]
    return abs(speed) < 0.1 && f["standstill"] == "true" &&
        (gear == null || gear == "park") &&
        controls!!.fields["enabled"] == "false" && controls.fields["active"] == "false"
}

internal fun driverModelSide(policy: TelemetrySnapshot?, now: Long): String? =
    if (!freshDriverSample(policy, now)) null else when (policy!!.fields["isRHD"]) {
        "true" -> "rightDriverData"
        "false" -> "leftDriverData"
        else -> null
    }

internal data class DrowsinessReading(
    val durationMs: Long = 0,
    val reliable: Boolean = false,
    val triggered: Boolean = false,
)

// Supplemental and experimental: temporal continuity is sampled, not guaranteed.
// Native driver monitoring never depends on this advisory.
internal class DrowsinessDetector {
    private var lastStamp: Long? = null
    private var lastSide: String? = null
    private var closedSince: Long? = null
    private var sampleCount = 0
    private var warned = false
    private var reading = DrowsinessReading()

    private fun resetClosure() {
        closedSince = null
        sampleCount = 0
        warned = false
        reading = DrowsinessReading()
    }

    fun evaluate(sample: TelemetrySnapshot?, side: String?, active: Boolean, now: Long): DrowsinessReading {
        if (!active || side == null || !freshDriverSample(sample, now)) {
            resetClosure()
            lastStamp = null
            lastSide = null
            return reading
        }
        val stamp = sample!!.capturedAtMs
        val previous = lastStamp
        if (lastSide != side || previous == null || stamp - previous > MAX_SAMPLE_GAP_MS || stamp < previous) {
            resetClosure()
            lastStamp = null
        }
        lastSide = side
        if (lastStamp == stamp) return reading.copy(triggered = false)
        lastStamp = stamp
        fun score(name: String) = sample.fields["$side.$name"]?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..1.0 }
        val left = score("leftBlinkProb")
        val right = score("rightBlinkProb")
        val face = score("faceProb")
        val glasses = score("sunglassesProb")
        if (left == null || right == null || face == null || face < 0.8 || glasses == null || glasses >= 0.5) {
            resetClosure()
            return reading
        }
        if (left < 0.8 || right < 0.8) {
            resetClosure()
            reading = DrowsinessReading(reliable = true)
            return reading
        }
        if (closedSince == null) closedSince = stamp
        sampleCount++
        val duration = stamp - closedSince!!
        val trigger = !warned && sampleCount >= 4 && duration >= CLOSURE_THRESHOLD_MS
        if (trigger) warned = true
        reading = DrowsinessReading(duration, true, trigger)
        return reading
    }
}
