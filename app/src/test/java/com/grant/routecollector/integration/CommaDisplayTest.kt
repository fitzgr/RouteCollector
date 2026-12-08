package com.grant.routecollector.integration

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CommaDisplayTest {
    private val client = DriveBuddyShadowClient("http://localhost/v1/advisory", "testing-token-long")
    private val now = 1_800_000_000_000L

    @Test fun speedRequiresTrustedFreshNumericCarState() {
        val payload = JSONObject()
            .put("schema", "drivebuddy.vehicle_telemetry.v1")
            .put("mode", "shadow_only")
            .put("source", "openpilot.carState")
            .put("appliedToVehicle", false)
            .put("available", true)
            .put("capturedAtMs", now)
            .put("signals", JSONObject().put("vEgo", 12.5).put("engineRunning", true))
        val sample = client.parseTelemetry(payload.toString())!!
        assertEquals(45f, sample.freshVehicleSpeed(now)!!, 0.01f)
        assertEquals(true, sample.engineRunning)
        assertNull(sample.freshVehicleSpeed(now + 2501))
        assertNull(sample.freshVehicleSpeed(now - 2501))

        for ((key, badValue) in listOf("source" to "GPS", "appliedToVehicle" to true,
            "mode" to "unknown", "capturedAtMs" to now.toString())) {
            val invalid = JSONObject(payload.toString()).put(key, badValue)
            assertNull(client.parseTelemetry(invalid.toString())!!.freshVehicleSpeed(now))
        }
        payload.getJSONObject("signals").put("vEgo", "12.5")
        assertNull(client.parseTelemetry(payload.toString())!!.freshVehicleSpeed(now))
        payload.put("available", false)
        assertNull(client.parseTelemetry(payload.toString()))
    }

    @Test fun confidenceAndSignKindAreValidatedBeforeQueueing() {
        val report = JSONObject()
            .put("id", "camera_01").put("capturedAtMs", now).put("speedKph", 60)
            .put("kind", "advance").put("confidence", 0.8)
            .put("latitude", 43.65).put("longitude", -79.38).put("bearing", 359)
        val sign = SignSuggestion.parse(report, now)!!
        assertEquals("advance", sign.kind)
        assertNull(SignSuggestion.parse(report, now + 60_001))
        for ((key, badValue) in listOf("confidence" to 0.79, "latitude" to 91,
            "speedKph" to "60", "kind" to "unknown", "bearing" to -1)) {
            assertNull(SignSuggestion.parse(JSONObject(report.toString()).put(key, badValue), now))
        }
        val queue = SignQueue()
        queue.offer(sign)
        queue.offer(sign.copy(id = "another_frame", latitude = 43.6501, bearing = 1))
        assertEquals(sign, queue.first)
        queue.resolve(sign)
        assertNull(queue.first)
        queue.offer(sign.copy(speedKph = 80))
        assertNull(queue.first)
        val boundary = sign.copy(id = "boundary", kind = "zone_begins")
        queue.offer(boundary)
        assertEquals(boundary, queue.first)
    }

    @Test fun previewSendsAuthenticatedDeltaAndRequiresMatchingSafeAck() {
        val token = "testing-token-long"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/cruise-preview") { exchange ->
            val request = JSONObject(exchange.requestBody.bufferedReader().use { it.readText() })
            val delta = request.getInt("deltaKph")
            val valid = exchange.requestMethod == "POST" &&
                exchange.requestHeaders.getFirst("X-DriveBuddy-Token") == token &&
                request.opt("schema") == "drivebuddy.cruise_preview.v1" &&
                request.opt("mode") == "shadow_only" && request.opt("appliedToVehicle") == false
            val ack = JSONObject()
                .put("schema", "drivebuddy.cruise_preview_ack.v1")
                .put("mode", "shadow_only").put("appliedToVehicle", false)
                .put("accepted", true).put("deltaKph", delta)
                .put("requestId", if (delta == 1) request.getString("requestId") else "wrong")
                .toString().toByteArray()
            exchange.sendResponseHeaders(if (valid) 200 else 400, ack.size.toLong())
            exchange.responseBody.use { it.write(ack) }
        }
        server.start()
        try {
            val local = DriveBuddyShadowClient("http://127.0.0.1:${server.address.port}/v1/advisory", token)
            local.sendCruisePreview(1)
            val error = assertThrows(IllegalStateException::class.java) { local.sendCruisePreview(-1) }
            assertEquals("Invalid display-only acknowledgement", error.message)
            assertThrows(IllegalArgumentException::class.java) { local.sendCruisePreview(0) }
        } finally {
            server.stop(0)
        }
    }

    @Test fun movingOrUnknownSpeedDefersReview() {
        assertFalse(canReviewSign(null, null))
        assertFalse(canReviewSign(0f, 0.1f))
        assertFalse(canReviewSign(0f, 20f))
        assertFalse(canReviewSign(20f, 0f))
        assertTrue(canReviewSign(null, 0f))
        assertTrue(canReviewSign(0f, null))
    }
}
