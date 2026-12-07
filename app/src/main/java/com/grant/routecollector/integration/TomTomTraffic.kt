package com.grant.routecollector.integration

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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
                    val closed: Boolean, val roadClass: String)
    fun fetch(apiKey: String, lat: Double, lon: Double): Flow {
        require(apiKey.isNotBlank()) { "TomTom key is missing" }
        require(lat in -90.0..90.0 && lon in -180.0..180.0)
        val point = URLEncoder.encode("$lat,$lon", "UTF-8")
        val key = URLEncoder.encode(apiKey, "UTF-8")
        val url = URL("https://api.tomtom.com/traffic/services/4/flowSegmentData/absolute/10/json?point=$point&unit=KMPH&key=$key")
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            connection.requestMethod = "GET"
            val status = connection.responseCode
            if (status != 200) throw IllegalStateException("TomTom HTTP $status")
            val data = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                .getJSONObject("flowSegmentData")
            return Flow(data.getInt("currentSpeed"), data.getInt("freeFlowSpeed"),
                data.optDouble("confidence", 0.0), data.optBoolean("roadClosure", false),
                data.optString("frc", "unknown"))
        } finally {
            connection.disconnect()
        }
    }
}
