package com.grant.routecollector.ui

import com.grant.routecollector.integration.DriveBuddyShadowClient.TelemetrySnapshot

// Advisory-only. These are user-selected alert thresholds, not estimates of fatigue.
internal object DriverAttentionDefaults {
    const val AWARENESS = 70
    const val EYE_DELAY_SECONDS = 2
    const val MIN_AWARENESS = 30
    const val MAX_AWARENESS = 90
    const val MIN_EYE_DELAY = 1
    const val MAX_EYE_DELAY = 4
}

internal class DriverAttentionWarnings {
    private var lastStamp: Long? = null
    private var lastLow = false
    private var eyeSince: Long? = null
    private var lastWarningAt: Long? = null

    private fun clearEvidence() {
        lastLow = false
        eyeSince = null
    }

    // A sample gap, invalid signal, stop or native alert breaks the evidence chain.
    fun evaluate(sample: TelemetrySnapshot?, moving: Boolean, awarenessThreshold: Int,
                 eyeDelaySeconds: Int, nowMs: Long): String? {
        val fields = sample?.fields
        if (!moving || sample == null || !sample.isFresh(nowMs) ||
            fields?.get("activePolicy") != "vision" ||
            fields["visionPolicyState.faceDetected"] != "true" ||
            fields["alertLevel"] != "none") {
            clearEvidence()
            return null
        }
        val stamp = sample.capturedAtMs
        val previous = lastStamp
        if (previous != null && stamp <= previous) return null
        if (previous == null || stamp - previous > 2000L) clearEvidence()
        lastStamp = stamp

        val awareness = fields["visionPolicyState.awarenessPercent"]?.toIntOrNull()
            ?.takeIf { it in 0..100 }
        val low = awareness != null && awareness <= awarenessThreshold.coerceIn(
            DriverAttentionDefaults.MIN_AWARENESS, DriverAttentionDefaults.MAX_AWARENESS)
        val repeatedLow = low && lastLow
        lastLow = low

        val eyeFlag = fields["visionPolicyState.isDistracted"] == "true" &&
            fields["visionPolicyState.distractedTypes.eye"] == "true"
        if (eyeFlag) {
            if (eyeSince == null) eyeSince = stamp
        } else eyeSince = null
        val eyePersistent = eyeSince?.let { stamp - it >= 1000L * eyeDelaySeconds.coerceIn(
            DriverAttentionDefaults.MIN_EYE_DELAY, DriverAttentionDefaults.MAX_EYE_DELAY) } == true

        if (!repeatedLow && !eyePersistent) return null
        if (lastWarningAt?.let { nowMs - it < 30_000L } == true) return null
        lastWarningAt = nowMs
        return "Possible reduced attention. Pull over safely if tired."
    }
}
