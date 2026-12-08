package com.grant.routecollector.integration

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal object DriveBuddyUpdater {
    const val RELEASE_PAGE = "https://github.com/fitzgr/RouteCollector/releases/tag/latest-debug"
    private const val MANIFEST = "https://github.com/fitzgr/RouteCollector/releases/download/latest-debug/update.json"
    private const val ACTIONS = "https://api.github.com/repos/fitzgr/RouteCollector/actions/workflows/android-debug-apk.yml/runs?per_page=10"

    data class Manifest(
        val code: Int,
        val name: String,
        val built: String,
        val duration: String?,
        val apkUrl: String,
        val changes: List<String>,
    ) {
        fun comparison(installed: Int): String = when {
            installed < code -> "New GitHub build available: $name (build $code)"
            installed == code -> "Installed build $installed matches GitHub build $code."
            else -> "Installed build $installed is newer than GitHub build $code."
        }
    }

    internal fun parseManifest(body: String): Manifest {
        val json = JSONObject(body)
        val code = json.opt("versionCode") as? Int ?: throw JSONException("Invalid versionCode")
        if (code <= 0) throw JSONException("Invalid versionCode")
        val apk = json.getString("apkUrl")
        val url = try {
            URL(apk)
        } catch (_: IOException) {
            throw JSONException("Invalid apkUrl")
        }
        if (url.protocol != "https" || url.host.isBlank()) throw JSONException("Invalid apkUrl")
        val changes = json.optJSONArray("changes")
        return Manifest(
            code,
            json.optString("versionName").ifBlank { code.toString() },
            json.optString("buildTime"),
            json.optString("buildDuration").takeIf { it.isNotBlank() },
            apk,
            if (changes == null) emptyList() else (0 until changes.length())
                .map { changes.optString(it) }.filter { it.isNotBlank() },
        )
    }

    suspend fun manifest(): Manifest = withContext(Dispatchers.IO) {
        parseManifest(readJson("$MANIFEST?check=${System.currentTimeMillis()}"))
    }

    suspend fun activeBuilds(): Int = withContext(Dispatchers.IO) {
        val runs = JSONObject(readJson(ACTIONS)).getJSONArray("workflow_runs")
        (0 until runs.length()).count { runs.getJSONObject(it).getString("status") != "completed" }
    }

    suspend fun download(url: String, cacheDir: File): File = withContext(Dispatchers.IO) {
        val dir = File(cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "routecollector-update.apk")
        request(url, readTimeoutMs = 30_000) { connection ->
            connection.inputStream.use { input -> apk.outputStream().use { input.copyTo(it) } }
        }
        apk
    }

    fun errorDescription(error: Exception): String = when (error) {
        is HttpError -> "HTTP ${error.status}"
        is JSONException -> "invalid response format"
        else -> error.javaClass.simpleName
    }

    private class HttpError(val status: Int) : IOException()

    private fun readJson(url: String): String = request(url) { connection ->
        connection.inputStream.bufferedReader().use { it.readText() }
    }

    private fun <T> request(url: String, readTimeoutMs: Int = 8000, read: (HttpURLConnection) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = readTimeoutMs
            connection.useCaches = false
            connection.setRequestProperty("Cache-Control", "no-cache, no-store")
            val status = connection.responseCode
            if (status != 200) throw HttpError(status)
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }
}
