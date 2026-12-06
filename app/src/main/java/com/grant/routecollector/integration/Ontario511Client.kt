package com.grant.routecollector.integration

import android.os.SystemClock
import org.json.JSONArray
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * First-stage phone-only Ontario 511 transport. No scheduled polling, alerts,
 * vehicle integration or credential storage is enabled by this class.
 * Invoke on an IO dispatcher. Keep one instance per application process.
 */
internal class Ontario511Client(private val developerKey: String) {
    enum class Feed(val path: String, val minimumIntervalMs: Long) {
        EVENTS("v2/get/event", 120_000L),
        ROAD_CONDITIONS("v3/get/roadconditions", 300_000L)
    }

    sealed interface Result {
        data class Data(val records: JSONArray, val receivedElapsedMs: Long) : Result
        data object NotConfigured : Result
        data object Rejected : Result
        data object RateLimited : Result
        data object Unavailable : Result
    }

    private val lastAttempt = mutableMapOf<Feed, Long>()
    private var blockedUntil = 0L

    @Synchronized
    private fun reserve(feed: Feed): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now < blockedUntil) return false
        val prior = lastAttempt[feed]
        if (prior != null && now - prior < feed.minimumIntervalMs) return false
        lastAttempt[feed] = now
        return true
    }

    @Synchronized
    private fun backOff() {
        blockedUntil = SystemClock.elapsedRealtime() + 300_000L
    }

    fun fetch(feed: Feed): Result {
        if (developerKey.isBlank()) return Result.NotConfigured
        if (!reserve(feed)) return Result.RateLimited
        var connection: HttpsURLConnection? = null
        return try {
            val key = URLEncoder.encode(developerKey.trim(), "UTF-8")
            val request = URL("https://511on.ca/api/" + feed.path + "?format=json&lang=en&key=" + key)
                .openConnection() as HttpsURLConnection
            connection = request
            request.requestMethod = "GET"
            request.instanceFollowRedirects = false
            request.connectTimeout = 8_000
            request.readTimeout = 12_000
            request.setRequestProperty("Accept", "application/json")
            when (request.responseCode) {
                200 -> {
                    val payload = request.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(8192)
                        val result = StringBuilder()
                        while (true) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            if (result.length + count > 16_000_000) {
                                throw java.io.IOException("Response too large")
                            }
                            result.append(buffer, 0, count)
                        }
                        result.toString()
                    }
                    Result.Data(JSONArray(payload), SystemClock.elapsedRealtime())
                }
                401, 403 -> Result.Rejected
                429 -> {
                    backOff()
                    Result.RateLimited
                }
                else -> Result.Unavailable
            }
        } catch (_: Exception) {
            // Do not log exception messages or the request URL: they may include the key.
            Result.Unavailable
        } finally {
            connection?.disconnect()
        }
    }
}
