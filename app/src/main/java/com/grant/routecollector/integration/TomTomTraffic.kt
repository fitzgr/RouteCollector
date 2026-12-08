package com.grant.routecollector.integration

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** Read-only TomTom traffic flow. Traffic speeds are NOT posted speed limits. */
object TomTomTraffic {
    private const val PREFS = "drivebuddy_tomtom"
    fun key(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("api_key", "") ?: ""
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false)
    fun configure(context: Context, apiKey: String, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("api_key", apiKey.trim()).putBoolean("enabled", enabled).apply()
    }
    data class Flow(val currentKph: Int, val freeFlowKph: Int, val confidence: Double,
                    val closed: Boolean, val roadClass: String, val direction: String? = null)

    internal data class Segment(val flow: Flow, val points: List<TrafficPoint>, val openLr: String?)

    private fun diagnostics(context: Context) =
        context.getSharedPreferences("drivebuddy_tomtom_diagnostics", Context.MODE_PRIVATE)

    internal fun startDrive(context: Context, driveId: Long): Boolean {
        val prefs = diagnostics(context)
        if (prefs.getLong("drive_id", -1L) == driveId) return false
        prefs.edit().putLong("drive_id", driveId).remove("records").apply()
        return true
    }

    private val torontoTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss z", Locale.CANADA)
        .withZone(ZoneId.of("America/Toronto"))

    private fun storedRecords(context: Context): String = diagnostics(context).getString("records", "").orEmpty()

    internal fun records(context: Context): String = formatDiagnosticRecords(storedRecords(context))

    internal fun formatDiagnosticRecords(records: String): String =
        records.split("\n\n").joinToString("\n\n") { record ->
            val timestamp = record.substringBefore('\n')
            try {
                torontoTime.format(Instant.parse(timestamp)) + record.substring(timestamp.length)
            } catch (_: DateTimeParseException) {
                record
            }
        }

    internal fun record(context: Context, driveId: Long, text: String) {
        val prefs = diagnostics(context)
        if (prefs.getLong("drive_id", -1L) != driveId) return
        val previous = storedRecords(context)
        prefs.edit().putString("records", if (previous.isEmpty()) text else "$text\n\n$previous").apply()
    }
    internal fun fetch(apiKey: String, lat: Double, lon: Double): Segment {
        require(apiKey.isNotBlank()) { "TomTom key is missing" }
        require(lat in -90.0..90.0 && lon in -180.0..180.0)
        val point = URLEncoder.encode("$lat,$lon", "UTF-8")
        val key = URLEncoder.encode(apiKey, "UTF-8")
        val url = URL("https://api.tomtom.com/traffic/services/4/flowSegmentData/absolute/10/json?point=$point&unit=KMPH&openLr=true&key=$key")
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            connection.requestMethod = "GET"
            val status = connection.responseCode
            if (status != 200) throw IllegalStateException("TomTom HTTP $status")
            val data = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                .getJSONObject("flowSegmentData")
            return parseSegment(data)
        } finally {
            connection.disconnect()
        }
    }

    internal fun parseSegment(data: JSONObject): Segment {
        val coordinates = data.optJSONObject("coordinates")?.optJSONArray("coordinate")
        val points = (0 until (coordinates?.length() ?: 0)).map { index ->
            coordinates?.optJSONObject(index)?.let {
                TrafficPoint(it.optDouble("latitude"), it.optDouble("longitude"))
            }
        }
        // A malformed vertex must not create an artificial edge across the gap.
        val geometry = if (points.all { it != null && it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }) {
            points.filterNotNull()
        } else emptyList()
        return Segment(
            Flow(data.getInt("currentSpeed"), data.getInt("freeFlowSpeed"),
                data.optDouble("confidence", 0.0), data.optBoolean("roadClosure", false),
                data.optString("frc", "unknown")),
            geometry,
            data.optString("openlr").takeIf { it.isNotBlank() && it != "null" }
        )
    }
}
