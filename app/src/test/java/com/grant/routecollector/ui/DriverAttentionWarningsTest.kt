package com.grant.routecollector.ui

import com.grant.routecollector.integration.DriveBuddyShadowClient.TelemetrySnapshot
import org.junit.Assert.*
import org.junit.Test

class DriverAttentionWarningsTest {
    private fun sample(stamp: Long, awareness: String = "90", eye: Boolean = false,
                       extra: Map<String, String> = emptyMap()) =
        TelemetrySnapshot(stamp, mapOf("activePolicy" to "vision", "alertLevel" to "none",
            "visionPolicyState.faceDetected" to "true", "visionPolicyState.awarenessPercent" to awareness,
            "visionPolicyState.isDistracted" to eye.toString(),
            "visionPolicyState.distractedTypes.eye" to eye.toString()) + extra)

    @Test fun higherAwarenessThresholdWarnsEarlier() {
        val high = DriverAttentionWarnings()
        val low = DriverAttentionWarnings()
        for (time in listOf(1000L, 2000L)) {
            val a = high.evaluate(sample(time, "75"), true, 80, 2, time)
            val b = low.evaluate(sample(time, "75"), true, 60, 2, time)
            assertNull(b)
            if (time == 2000L) assertNotNull(a) else assertNull(a)
        }
    }

    @Test fun eyeDelayIsAdjustableAndDuplicateFramesDoNotCount() {
        val fast = DriverAttentionWarnings()
        val slow = DriverAttentionWarnings()
        for (time in listOf(1000L, 1000L, 2000L)) {
            val a = fast.evaluate(sample(time, eye = true), true, 70, 1, time)
            val b = slow.evaluate(sample(time, eye = true), true, 70, 3, time)
            assertNull(b)
            if (time == 2000L) assertNotNull(a) else assertNull(a)
        }
    }

    @Test fun noWarningWhenStoppedStaleMissingOrNativeAlert() {
        val warnings = DriverAttentionWarnings()
        assertNull(warnings.evaluate(sample(1000, "10"), false, 90, 1, 1000))
        assertNull(warnings.evaluate(sample(2000, "10"), true, 90, 1, 6000))
        assertNull(warnings.evaluate(sample(7000, "10", extra = mapOf("activePolicy" to "wheeltouch")),
            true, 90, 1, 7000))
        assertNull(warnings.evaluate(sample(8000, "10", extra = mapOf("alertLevel" to "one")),
            true, 90, 1, 8000))
        assertNull(warnings.evaluate(sample(9000, "invalid", extra = mapOf("visionPolicyState.faceDetected" to "false")),
            true, 90, 1, 9000))
        assertNull(warnings.evaluate(sample(10000, "10"), true, 90, 1, 10000))
    }

    @Test fun gapResetsEvidenceAndCooldownPreventsRepeatedAnnouncements() {
        val warnings = DriverAttentionWarnings()
        assertNull(warnings.evaluate(sample(1000, "20"), true, 70, 1, 1000))
        assertNull(warnings.evaluate(sample(4000, "20"), true, 70, 1, 4000))
        assertNotNull(warnings.evaluate(sample(5000, "20"), true, 70, 1, 5000))
        assertNull(warnings.evaluate(sample(6000, "20"), true, 70, 1, 6000))
    }
}
