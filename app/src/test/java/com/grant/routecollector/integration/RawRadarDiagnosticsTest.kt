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

    @Test fun barsAlwaysMatchDisplayedRawValuesIncludingInactiveRadar() {
        for (signal in BlindspotSignal.entries) {
            val body = payload()
            val fields = body.getJSONObject("signals")
            for (channel in BlindspotSignal.entries) fields.put(channel.field, channel == signal)
            val sample = requireNotNull(client.parseTelemetry(body.toString())?.rawRadar)
            val frame = sample.displayFrame(now)
            for (channel in BlindspotSignal.entries) {
                assertEquals(channel == signal, frame[channel])
                assertEquals(
                    if (channel == signal) BlindspotReading.DETECTED else BlindspotReading.MONITORING,
                    frame.indicators[channel],
                )
            }
            fields.put(signal.field, false)
            val changed = requireNotNull(client.parseTelemetry(body.toString())?.rawRadar).displayFrame(now)
            assertEquals(false, changed[signal])
            assertEquals(BlindspotReading.MONITORING, changed.indicators[signal])
            fields.remove(signal.field)
            val lost = requireNotNull(client.parseTelemetry(body.toString())?.rawRadar).displayFrame(now)
            assertNull(lost[signal])
            assertEquals(BlindspotReading.UNAVAILABLE, lost.indicators[signal])
            assertEquals(BlindspotReading.UNAVAILABLE, sample.displayFrame(now + 2501).indicators[signal])
        }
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

    @Test fun diagnosticJournalPreservesMissingExpiredAndFailedResponseReasons() {
        val body = payload()
        val sample = requireNotNull(client.parseTelemetry(body.toString())?.rawRadar)
        val start = RadarDiagnosticJournal().response(sample, now + 10, 500L, 15L)
        assertEquals("Radar timestamp current", start.lastOutcome)
        assertEquals("10 ms", start.radarAge(now + 10))
        assertEquals("100 ms", start.responseAge(600L))
        assertEquals("Radar timestamp expired", sample.diagnosticReason(now + 2001))
        assertEquals("Radar timestamp ahead of phone", sample.diagnosticReason(now - 2001))
        val failed = start.failure("IOException", now + 100, 600L)
        assertEquals("Request failed: IOException", failed.lastOutcome)
        assertEquals(2, failed.transitions.size)
        assertTrue(failed.report(now + 3000, 800L, "Unavailable").contains("300 ms"))
        val repeated = failed.failure("IOException", now + 200, 700L)
        assertEquals(failed.transitions, repeated.transitions)

        body.getJSONObject("signals").remove("bsmCapturedAtMs")
        val missing = requireNotNull(client.parseTelemetry(body.toString())?.rawRadar)
        val next = failed.response(missing, now, 750L, 10L)
        assertEquals("Radar timestamp missing/invalid", next.lastOutcome)
        assertEquals("missing", next.radarAge(now))
        assertNull(missing.displayFrame(now)[BlindspotSignal.LEFT_ADJACENT])
        assertEquals(true, missing.displayFrame(now)[BlindspotSignal.LEFT_BLINDSPOT])
        assertEquals("Response has no trusted car state", next.response(null, now, 900L, 20L).lastOutcome)
    }

    @Test fun rejectsUnavailableOrUntrustedSource() {
        assertNull(client.parseTelemetry(payload().put("available", false).toString()))
        assertNull(client.parseTelemetry(payload().put("source", "other").toString())?.rawRadar)
    }
}
