package com.grant.routecollector.integration

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * Advisory-only Drive Buddy speed suggestion. NEVER commands Toyota, CAN or
 * openpilot cruise/longitudinal control.
 */
class DriveBuddyShadowClient(private val endpointUrl: String, private val token: String) {
    companion object {
        // User-requested *display-only* preference. This may exceed posted limits.
        const val SPEED_OFFSET_KPH = 8
        private val telemetryMetadata = setOf("available", "capturedAtMs", "schema", "mode", "source", "appliedToVehicle")
    }

    init {
        require(endpointUrl.startsWith("http://") || endpointUrl.startsWith("https://"))
        require(token.length >= 16)
    }

    data class BlindspotStatus(
        val leftOccupied: Boolean,
        val rightOccupied: Boolean,
    )

    data class TelemetrySnapshot(
        val capturedAtMs: Long,
        val fields: Map<String, String>,
        val engineRunning: Boolean? = null,
        val vehicleSpeedKph: Float? = null,
    ) {
        fun freshVehicleSpeed(nowMs: Long) = vehicleSpeedKph?.takeIf { isFresh(nowMs) }

        fun isFresh(nowMs: Long): Boolean = capturedAtMs in (nowMs - 2500L)..(nowMs + 2500L)
    }

    fun readTelemetry(): TelemetrySnapshot? {
        require(endpointUrl.endsWith("/v1/advisory"))
        return parseTelemetry(request("/v1/telemetry"))
    }

    internal fun sendCruisePreview(deltaKph: Int) {
        require(deltaKph == 1 || deltaKph == -1)
        val requestId = java.util.UUID.randomUUID().toString()
        val body = JSONObject()
            .put("schema", "drivebuddy.cruise_preview.v1")
            .put("mode", "shadow_only")
            .put("appliedToVehicle", false)
            .put("requestId", requestId)
            .put("deltaKph", deltaKph)
            .put("timestampMs", System.currentTimeMillis())
        val ack = JSONObject(request("/v1/cruise-preview", body))
        check(ack.opt("schema") == "drivebuddy.cruise_preview_ack.v1" &&
            ack.opt("mode") == "shadow_only" && ack.opt("appliedToVehicle") == false &&
            ack.opt("accepted") == true && ack.opt("requestId") == requestId &&
            ack.opt("deltaKph") == deltaKph) { "Invalid display-only acknowledgement" }
    }

    internal fun readSignSuggestions(): List<SignSuggestion> {
        val payload = JSONObject(request("/v1/sign-suggestions"))
        require(payload.opt("schema") == "drivebuddy.sign_suggestions.v1" &&
            payload.opt("mode") == "shadow_only" && payload.opt("appliedToVehicle") == false)
        if (payload.opt("available") != true) return emptyList()
        require(payload.opt("source") == "openpilot.camera")
        val items = payload.getJSONArray("suggestions")
        require(items.length() <= 32)
        val now = System.currentTimeMillis()
        return (0 until items.length()).mapNotNull { index ->
            items.optJSONObject(index)?.let { SignSuggestion.parse(it, now) }
        }
    }

    private fun request(path: String, body: JSONObject? = null): String {
        require(endpointUrl.endsWith("/v1/advisory"))
        val connection = URL(endpointUrl.removeSuffix("/v1/advisory") + path)
            .openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            connection.setRequestProperty("X-DriveBuddy-Token", token)
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            check(status == 200) { "HTTP $status" }
            val limit = 16 * 1024
            return connection.inputStream.bufferedReader().use { reader ->
                val chars = CharArray(limit + 1)
                var count = 0
                while (count <= limit) {
                    val read = reader.read(chars, count, chars.size - count)
                    if (read < 0) break
                    count += read
                }
                check(count <= limit) { "Receiver response too large" }
                String(chars, 0, count)
            }
        } finally {
            connection.disconnect()
        }
    }

    internal fun parseTelemetry(body: String): TelemetrySnapshot? {
        val payload = JSONObject(body)
        if (payload.opt("available") == false) return null
        val timestamp = payload.getLong("capturedAtMs")
        require(timestamp > 0)
        val fields = payload.optJSONObject("signals") ?: payload
        val readings = fields.keys().asSequence().sorted().mapNotNull { key ->
            if (fields === payload && key in telemetryMetadata) return@mapNotNull null
            val value = fields.opt(key)
            if (value is Number || value is String || value is Boolean) {
                key.take(80) to value.toString().take(160)
            } else null
        }.take(32).toMap()
        require(readings.isNotEmpty()) { "Telemetry contains no signals" }
        val engineRunning = if (payload.opt("available") == true &&
            payload.opt("capturedAtMs").let { it is Int || it is Long }) {
            payload.optJSONObject("signals")?.opt("engineRunning") as? Boolean
        } else null
        val vehicleSpeed = if (payload.opt("schema") == "drivebuddy.vehicle_telemetry.v1" &&
            payload.opt("mode") == "shadow_only" && payload.opt("source") == "openpilot.carState" &&
            payload.opt("available") == true && payload.opt("appliedToVehicle") == false &&
            payload.opt("capturedAtMs").let { it is Int || it is Long }) {
            (payload.optJSONObject("signals")?.opt("vEgo") as? Number)?.toDouble()
                ?.takeIf { it in 0.0..100.0 }?.times(3.6)?.toFloat()
        } else null
        return TelemetrySnapshot(timestamp, readings, engineRunning, vehicleSpeed)
    }

    /**
     * GETs an authenticated read-only snapshot from the Comma receiver.
     * A null return means unsupported, stale, disconnected or invalid;
     * it never means that both blind spots are clear.
     */
    fun readConsole(): List<String> {
        require(endpointUrl.endsWith("/v1/advisory"))
        val connection = URL(endpointUrl.removeSuffix("/v1/advisory") + "/v1/console")
            .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 2000
            connection.readTimeout = 2000
            connection.setRequestProperty("X-DriveBuddy-Token", token)
            if (connection.responseCode != 200) error("HTTP ${connection.responseCode}")
            val payload = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            require(payload.optString("schema") == "drivebuddy.receiver_console.v1")
            require(payload.optString("mode") == "shadow_only" && !payload.optBoolean("appliedToVehicle", true))
            val entries = payload.getJSONArray("entries")
            return (0 until entries.length()).map { index ->
                val e = entries.getJSONObject(index)
                val time = java.text.DateFormat.getTimeInstance().format(java.util.Date(e.optLong("receivedAtMs")))
                "$time  ${e.optString("source")}  ${e.optInt("postedSpeedKph")} -> ${e.optInt("targetSpeedKph")} km/h (shadow)"
            }
        } finally {
            connection.disconnect()
        }
    }

    fun readBlindspots(): BlindspotStatus? {
        require(endpointUrl.endsWith("/v1/advisory")) {
            "Receiver URL must end in /v1/advisory"
        }
        val statusUrl = endpointUrl.removeSuffix("/v1/advisory") + "/v1/blindspots"
        val connection = (URL(statusUrl).openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 1000
            connection.readTimeout = 1000
            connection.setRequestProperty("X-DriveBuddy-Token", token)
            if (connection.responseCode != 200) return null
            val snapshot = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            if (snapshot.optString("schema") != "drivebuddy.blindspot_status.v1" ||
                snapshot.optString("mode") != "shadow_only" ||
                snapshot.optString("source") != "openpilot.carState" ||
                snapshot.optBoolean("appliedToVehicle", true) ||
                !snapshot.optBoolean("available", false) ||
                snapshot.opt("leftBlindspot") !is Boolean ||
                snapshot.opt("rightBlindspot") !is Boolean) return null
            val timestamp = snapshot.optLong("capturedAtMs", -1L)
            if (timestamp <= 0L || kotlin.math.abs(System.currentTimeMillis() - timestamp) > 2500L) return null
            return BlindspotStatus(
                leftOccupied = snapshot.getBoolean("leftBlindspot"),
                rightOccupied = snapshot.getBoolean("rightBlindspot"),
            )
        } finally {
            connection.disconnect()
        }
    }

    fun send(
        postedSpeedKph: Int,
        collected: Boolean,
        driveId: Long,
        timestampMs: Long = System.currentTimeMillis(),
        manualTest: Boolean = false,
    ): Boolean {
        require(postedSpeedKph in 20..130)
        val suggestedCruiseKph = postedSpeedKph + SPEED_OFFSET_KPH
        val body = JSONObject().apply {
            put("schema", "drivebuddy.speed_advisory.v2")
            put("mode", "shadow_only")
            put("postedSpeedKph", postedSpeedKph)
            put("offsetKph", SPEED_OFFSET_KPH)
            put("targetSpeedKph", suggestedCruiseKph)
            put("source", if (manualTest) "manual_test" else if (collected) "collected" else "osm")
            put("driveId", driveId.toString())
            put("timestampMs", timestampMs)
        }.toString()

        val connection = (URL(endpointUrl).openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 1000
            connection.readTimeout = 1000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("X-DriveBuddy-Token", token)
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status in 500..599) throw IOException("HTTP $status")
            if (status != 200) return false
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            val ack = JSONObject(response)
            return ack.optBoolean("accepted", false) &&
                !ack.optBoolean("appliedToVehicle", true) &&
                ack.optInt("postedSpeedKph", -1) == postedSpeedKph &&
                ack.optInt("targetSpeedKph", -1) == suggestedCruiseKph
        } finally {
            connection.disconnect()
        }
    }
}
