package com.grant.routecollector.integration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TelemetryExpansionTest {
    private val client = DriveBuddyShadowClient("http://localhost/v1/advisory", "example-test-token")
    private val controls = """
        {"schema":"drivebuddy.telemetry.controls_state.v1","source":"openpilot.controlsState",
         "mode":"shadow_only","appliedToVehicle":false,"available":true,"capturedAtMs":10000,
         "signals":{"enabled":false,"active":true,"ignored":42}}
    """.trimIndent()

    @Test fun controlsAcceptsOnlyShadowTelemetryWithBooleanFlags() {
        val sample = requireNotNull(client.parseControlsTelemetry(controls))
        assertEquals(mapOf("enabled" to "false", "active" to "true"), sample.fields)
        assertFalse(sample.isFresh(12_501))
        assertNull(client.parseControlsTelemetry(controls.replace("\"available\":true", "\"available\":false")))
        assertThrows(IllegalArgumentException::class.java) {
            client.parseControlsTelemetry(controls.replace("\"appliedToVehicle\":false", "\"appliedToVehicle\":true"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            client.parseControlsTelemetry(controls.replace("\"enabled\":false", "\"enabled\":0"))
        }
    }

    @Test fun legacyPilotReadsNestedAndTopLevelSignals() {
        val signals = """"vEgo":12.5,"aEgo":-0.5,"steeringAngleDeg":-3.0"""
        val expected = mapOf("vEgo" to "12.5", "aEgo" to "-0.5", "steeringAngleDeg" to "-3.0")
        assertEquals(expected, client.parseTelemetry("""{"capturedAtMs":10000,"signals":{$signals}}""")?.fields)
        assertEquals(expected, client.parseTelemetry("""{"capturedAtMs":10000,$signals}""")?.fields)
    }

    @Test fun diagnosticRecordsRenderTorontoWinterAndSummerTimes() {
        val records = "2026-01-15T04:30:00Z\nTraffic request failed\n\n2026-07-15T04:30:00Z\nTraffic received\n\nOlder note"
        assertEquals(
            "2026-01-14 23:30:00 EST\nTraffic request failed\n\n2026-07-15 00:30:00 EDT\nTraffic received\n\nOlder note",
            TomTomTraffic.formatDiagnosticRecords(records),
        )
    }
}
