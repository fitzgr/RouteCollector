package com.grant.routecollector.integration

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RawRadarDiagnosticsTest {
    private val now = 100_000L
    private val client = DriveBuddyShadowClient("http://localhost/v1/advisory", "1234567890123456")

    private fun payload() = JSONObject("""
        {"schema":"drivebuddy.vehicle_telemetry.v1","mode":"shadow_only","available":true,
        "appliedToVehicle":false,"source":"openpilot.carState","capturedAtMs":$now,
        "signals":{"bsmCapturedAtMs":$now,"bsmDetectionActive":false,
        "bsmAdjacentEnabled":false,"bsmApproachingEnabled":false,
        "leftAdjacent":true,"rightAdjacent":false,"leftApproaching":false,
        "rightApproaching":true,"leftBlindspot":true,"rightBlindspot":false}}
    """)

    @Test fun readsSixIndependentRawBooleansEvenWithInactiveDetection() {
        val sample = requireNotNull(client.parseTelemetry(payload().toString())?.rawRadar)
        val expected = mapOf("leftAdjacent" to true, "rightAdjacent" to false,
            "leftApproaching" to false, "rightApproaching" to true,
            "leftBlindspot" to true, "rightBlindspot" to false, "bsmDetectionActive" to false)
        expected.forEach { (field, value) -> assertEquals(value, sample.value(field, now)) }
        assertEquals(now, sample.freshRadarTimestamp(now))
    }

    @Test fun expiresRadarAndCarStateSeparatelyAndRejectsNonBooleanValues() {
        val body = payload()
        body.getJSONObject("signals").put("leftAdjacent", "true").remove("rightApproaching")
        val sample = requireNotNull(client.parseTelemetry(body.toString())?.rawRadar)
        assertNull(sample.value("leftAdjacent", now))
        assertNull(sample.value("rightApproaching", now))
        assertNull(sample.value("rightAdjacent", now + 2001))
        assertNull(sample.freshRadarTimestamp(now + 2001))
        assertEquals(true, sample.value("leftBlindspot", now + 2001))
        assertNull(sample.value("leftBlindspot", now + 2501))
        assertNull(sample.value("leftBlindspot", now - 2501))
    }

    @Test fun missingRadarTimestampDoesNotHideValidCarStateBlindspot() {
        val body = payload()
        body.getJSONObject("signals").remove("bsmCapturedAtMs")
        val sample = requireNotNull(client.parseTelemetry(body.toString())?.rawRadar)
        assertNull(sample.value("leftAdjacent", now))
        assertEquals(true, sample.value("leftBlindspot", now))
    }

    @Test fun rejectsUnavailableOrUntrustedSource() {
        assertNull(client.parseTelemetry(payload().put("available", false).toString()))
        assertNull(client.parseTelemetry(payload().put("source", "other").toString())?.rawRadar)
    }
}
