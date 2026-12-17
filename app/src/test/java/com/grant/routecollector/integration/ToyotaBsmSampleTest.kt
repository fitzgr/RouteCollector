package com.grant.routecollector.integration

import com.grant.routecollector.integration.BlindspotReading.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToyotaBsmSampleTest {
    private val now = 100_000L
    private val client = DriveBuddyShadowClient("http://localhost/v1/advisory", "1234567890123456")

    private fun payload(timestamp: Long = now) = JSONObject("""
        {"schema":"drivebuddy.vehicle_telemetry.v1","mode":"shadow_only","available":true,
        "appliedToVehicle":false,"source":"openpilot.carState","capturedAtMs":$now,
        "signals":{"bsmCapturedAtMs":$timestamp,"bsmDetectionActive":true,
        "bsmAdjacentEnabled":true,"bsmApproachingEnabled":true}}
    """)

    private fun indicators(payload: JSONObject?, time: Long = now) =
        payload?.let { client.parseTelemetry(it.toString()) }?.toyotaBsm?.indicators(time)
            ?: BlindspotIndicators()

    @Test fun allSixChannelsAreIndependentAndRequireBooleans() {
        for (detected in BlindspotSignal.entries) {
            val body = payload()
            val fields = body.getJSONObject("signals")
            BlindspotSignal.entries.forEach { fields.put(it.field, it == detected) }
            BlindspotSignal.entries.forEach {
                assertEquals(if (it == detected) DETECTED else MONITORING, indicators(body)[it])
            }
            fields.put(detected.field, "true")
            assertEquals(UNAVAILABLE, indicators(body)[detected])
            fields.remove(detected.field)
            assertEquals(UNAVAILABLE, indicators(body)[detected])
        }
    }

    @Test fun missingMetadataAndDisabledRadarUnavailableButLowSpeedStillMonitors() {
        val body = payload()
        val fields = body.getJSONObject("signals")
        val signal = BlindspotSignal.LEFT_ADJACENT
        fields.put(signal.field, false).put(requireNotNull(signal.enableField), false)
        assertEquals(UNAVAILABLE, indicators(body)[signal])
        fields.put(requireNotNull(signal.enableField), true).put("bsmDetectionActive", false)
        assertEquals(MONITORING, indicators(body)[signal])
        fields.remove("bsmDetectionActive")
        assertEquals(UNAVAILABLE, indicators(body)[signal])
        fields.put("bsmDetectionActive", true).remove("bsmCapturedAtMs")
        assertEquals(UNAVAILABLE, indicators(body)[signal])
    }

    @Test fun staleFrameDisconnectAndReconnect() {
        val signal = BlindspotSignal.RIGHT_APPROACHING
        val body = payload()
        body.getJSONObject("signals").put(signal.field, true)
        assertEquals(DETECTED, indicators(body)[signal])
        assertEquals(UNAVAILABLE, indicators(body, now + 2001)[signal])
        assertEquals(UNAVAILABLE, indicators(body, now - 2001)[signal])
        assertEquals(UNAVAILABLE, indicators(null)[signal])
        assertEquals(UNAVAILABLE, indicators(body.put("available", false))[signal])
        assertEquals(DETECTED, indicators(body.put("available", true))[signal])
    }

    @Test fun combinedFlagsUseCarStateFreshnessIndependentlyOfRadar() {
        val body = payload()
        val fields = body.getJSONObject("signals")
        fields.put("leftBlindspot", true).put("rightBlindspot", false)
            .put("leftAdjacent", true)
        assertEquals(DETECTED, indicators(body, now + 2001)[BlindspotSignal.LEFT_BLINDSPOT])
        assertEquals(MONITORING, indicators(body, now + 2001)[BlindspotSignal.RIGHT_BLINDSPOT])
        assertEquals(UNAVAILABLE, indicators(body, now + 2001)[BlindspotSignal.LEFT_ADJACENT])
        assertEquals(UNAVAILABLE, indicators(body, now + 2501)[BlindspotSignal.LEFT_BLINDSPOT])
        fields.remove("bsmCapturedAtMs")
        assertEquals(DETECTED, indicators(body)[BlindspotSignal.LEFT_BLINDSPOT])
        assertEquals(UNAVAILABLE, indicators(body)[BlindspotSignal.LEFT_ADJACENT])
        fields.remove("leftBlindspot")
        assertEquals(UNAVAILABLE, indicators(body)[BlindspotSignal.LEFT_BLINDSPOT])
    }

    @Test fun simulationExercisesEverySectionWithoutLiveData() {
        for (selected in BlindspotSignal.entries) {
            val test = BlindspotIndicators.test(setOf(selected))
            BlindspotSignal.entries.forEach {
                assertEquals(if (it == selected) DETECTED else MONITORING, test[it])
                assertEquals(UNAVAILABLE, indicators(null)[it])
            }
        }
    }
}
