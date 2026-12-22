package com.grant.routecollector.ui

import com.grant.routecollector.integration.DriveBuddyShadowClient.TelemetrySnapshot
import org.junit.Assert.*
import org.junit.Test

class DriverMonitoringConsoleTest {
    @Test fun missingFieldsAreUnknownAndNeverReportAttention() {
        val summary = driverPolicySummary(emptyMap())
        assertTrue(summary.contains("Awareness ?"))
        assertTrue(summary.contains("Face ?"))
        assertTrue(summary.contains("Distracted ?"))
    }

    @Test fun summaryUsesActivePolicyAndDistractionReason() {
        val summary = driverPolicySummary(mapOf("activePolicy" to "vision", "alertLevel" to "two",
            "visionPolicyState.awarenessPercent" to "42", "visionPolicyState.faceDetected" to "true",
            "visionPolicyState.isDistracted" to "true", "visionPolicyState.distractedTypes.eye" to "true"))
        assertTrue(summary.contains("Awareness 42%"))
        assertTrue(summary.contains("Alert two"))
        assertTrue(summary.contains("Distracted Yes (eye)"))
    }

    @Test fun historyDeduplicatesEachStreamAndRetainsThirty() {
        var history = emptyList<DriverConsoleSample>()
        for (stamp in 1L..20L) {
            val policy = DriverConsoleSample("driverMonitoringState", TelemetrySnapshot(stamp, mapOf("alertLevel" to "none")))
            val model = DriverConsoleSample("driverStateV2", TelemetrySnapshot(stamp, mapOf("frameId" to "$stamp")))
            history = retainDriverSamples(history, policy)
            history = retainDriverSamples(history, model)
            history = retainDriverSamples(history, policy)
        }
        assertEquals(30, history.size)
        assertEquals(6L, history.first().sample.capturedAtMs)
        assertEquals(20L, history.last().sample.capturedAtMs)
    }
}
