package com.grant.routecollector.integration

import android.content.Context
import android.location.Location
import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal object TrafficAlerts {
    val vault = TrafficKey("drivebuddy_511_v1", "ontario511")
    val ticker = MutableStateFlow("")
    val status = MutableStateFlow("")
    var revision = 0
    fun changed() {
        revision++
        ticker.value = ""
        status.value = ""
    }
}

private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
private class TrafficHttpFailure(val code: Int) : Exception()

private fun request(path: String, key: String): JSONArray {
    val connection = URL(path + "&key=" + encode(key)).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 8000
        connection.readTimeout = 12000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        val code = connection.responseCode
        if (code != 200) throw TrafficHttpFailure(code)
        val body = connection.inputStream.bufferedReader().use { it.readText() }
        return if (path.startsWith("https://511on.ca/")) JSONArray(body)
            else JSONObject(body).getJSONArray("incidents")
    } finally {
        connection.disconnect()
    }
}

private data class Batch(val reports: List<Report>, val status: String)

private suspend fun fetch(context: Context, here: Fix, tom: String) = coroutineScope {
    val key = TrafficAlerts.vault.key(context)
    val paths = mutableMapOf<String, String>()
    if (key.isNotBlank()) {
        paths["Events"] = "v2/get/event"
        paths["Conditions"] = "v3/get/roadconditions"
        paths["Alerts"] = "v2/get/alerts"
    }
    if (tom.isNotBlank()) paths["TomTom incidents"] = ""
    paths.map { (source, endpoint) -> async(Dispatchers.IO) {
        val api = when (source) {
            "Events" -> TrafficApiEndpoint.ON_EVENTS
            "Conditions" -> TrafficApiEndpoint.ON_CONDITIONS
            "Alerts" -> TrafficApiEndpoint.ON_ALERTS
            else -> TrafficApiEndpoint.TOM_INCIDENTS
        }
        val ticket = TrafficApiDiagnostics.begin(api)
        try {
            val rows = if (endpoint.isNotEmpty()) request("https://511on.ca/api/$endpoint?format=json&lang=en", key)
            else {
                val dx = 0.091 / kotlin.math.cos(Math.toRadians(here.lat))
                val box = listOf(here.lon-dx, here.lat-0.091, here.lon+dx, here.lat+0.091).joinToString(",")
                val fields = encode("{incidents{geometry{type,coordinates},properties{id,iconCategory,roadNumbers,startTime,endTime,timeValidity}}}")
                request("https://api.tomtom.com/traffic/services/5/incidentDetails?bbox=$box&fields=$fields&timeValidityFilter=present", tom)
            }
            val now = System.currentTimeMillis()/1000
            val notices = mutableListOf<String>()
            val reports = (0 until rows.length()).mapNotNull { i ->
                runCatching {
                    val o = rows.getJSONObject(i)
                    when {
                        endpoint.isEmpty() -> TrafficReports.tomtom(o, now)
                        source == "Alerts" -> {
                            TrafficReports.regionalNotice(o, now)?.let { notices += it }
                            null
                        }
                        else -> TrafficReports.ontario(o, source == "Conditions", now)
                    }
                }.getOrNull()
            }
            ensureActive()
            TrafficApiDiagnostics.finish(ticket, "OK ${rows.length()}",
                "HTTP 200; ${rows.length()} records received; ${reports.size} usable reports" +
                    if (source == "Alerts") "; ${notices.size} regional notices (location unverified)" else "")
            Batch(reports, "$source received" + if (notices.isEmpty()) "" else
                " (regional, location unverified)\n" + notices.distinct().joinToString("\n"))
        } catch (e: CancellationException) {
            TrafficApiDiagnostics.finish(ticket, "Cancelled", "Check cancelled")
            throw e
        } catch (e: Exception) {
            ensureActive()
            val reason = if (e is TrafficHttpFailure) "HTTP ${e.code}" else e.javaClass.simpleName
            TrafficApiDiagnostics.finish(ticket, if (e is TrafficHttpFailure) reason else "Failed", reason)
            Batch(emptyList(), "$source unavailable")
        }
    } }.awaitAll()
}

internal class TrafficMonitor(private val context: Context, private val scope: CoroutineScope,
    private val announce: (String) -> Boolean) {
    private var job: Job? = null
    private var cacheExpiry: Job? = null
    private var expiry: Job? = null
    private var next = 0L
    private var revision = -1
    private var tomKey = ""
    private var reports = emptyList<Report>()
    private var flowSample: Pair<TomTomTraffic.Segment, Long>? = null

    fun updateFlow(segment: TomTomTraffic.Segment?) {
        flowSample = segment?.let { it to (System.currentTimeMillis() / 1000) }
    }
    private var roadFix: Location? = null
    private var roads = emptySet<String>()
    private val spoken = mutableMapOf<String, Long>()
    private var quietUntil = 0L

    fun reset() {
        job?.cancel()
        cacheExpiry?.cancel()
        expiry?.cancel()
        roadFix = null
        next = 0
        quietUntil = 0
        spoken.clear()
        reports = emptyList()
        flowSample = null
        TrafficAlerts.ticker.value = ""
        TrafficAlerts.status.value = ""
    }

    fun clearRoad() {
        roadFix = null
        roads = emptySet()
        TrafficApiDiagnostics.lookAhead.value = "Waiting for reliable road and heading"
        TrafficAlerts.ticker.value = ""
    }

    fun road(location: Location, name: String?, ref: String, offset: Float) {
        roadFix = location.takeIf { offset <= 20 && it.hasAccuracy() && it.accuracy <= 25 && it.hasBearing() && it.speed >= 3 }
        roads = listOfNotNull(name, ref).map(TrafficReports::road).filter(String::isNotBlank).toSet()
    }

    fun poll(l: Location, hereReports: List<Report> = emptyList(), hereVoice: Boolean = true) {
        val time = SystemClock.elapsedRealtime()
        val tom = if (TomTomTraffic.enabled(context)) TomTomTraffic.key(context) else ""
        if (revision != TrafficAlerts.revision || tomKey != tom) {
            reset()
            revision = TrafficAlerts.revision
            tomKey = tom
        }
        val here = Fix(l.latitude, l.longitude)
        if (time >= next && job?.isActive != true) {
            next = time + 90000
            job = scope.launch(Dispatchers.Main) {
                val batches = withContext(Dispatchers.IO) { fetch(context, here, tom) }
                if (revision == TrafficAlerts.revision) {
                    reports = batches.flatMap { it.reports }
                    TrafficAlerts.status.value = batches.joinToString("\n") { it.status }
                    cacheExpiry?.cancel()
                    cacheExpiry = scope.launch(Dispatchers.Main) {
                        delay(120000)
                        reports = emptyList()
                        TrafficAlerts.status.value = ""
                    }
                }
            }
        }
        val anchor = roadFix
        val bearing = l.bearing.toDouble()
        val valid = anchor != null && l.hasAccuracy() && l.accuracy <= 25 && l.hasBearing() &&
            l.speed >= 3 && time - l.elapsedRealtimeNanos/1000000 in 0..5000 &&
            time - anchor.elapsedRealtimeNanos/1000000 in 0..45000 && anchor.distanceTo(l) <= 1200 &&
            TrafficReports.delta(anchor.bearing.toDouble(), bearing) <= 22
        if (!valid) {
            roadFix = null
            TrafficApiDiagnostics.lookAhead.value = "Waiting for reliable road and heading"
            TrafficAlerts.ticker.value = ""
            return
        }
        val now = System.currentTimeMillis()/1000
        val matches = (TrafficReports.matches(reports + hereReports, roads, here, bearing, now) +
            listOfNotNull(flowSample?.let { (segment, sampledAt) ->
                flowWarning(segment, here, l.bearing, roads.firstOrNull().orEmpty(), now, sampledAt)
            })).sortedWith(compareByDescending<Match> { it.report.priority }.thenBy { it.metres })
        TrafficApiDiagnostics.lookAhead.value = "${matches.size} matched ahead" +
            if (matches.isEmpty()) "" else " · " + matches.flatMap { it.sources }.distinct().joinToString(" + ")
        TrafficAlerts.ticker.value = matches.take(4).joinToString("   |   ") { it.tickerMessage }
        expiry?.cancel()
        if (matches.isEmpty()) return
        expiry = scope.launch(Dispatchers.Main) {
            delay(8000)
            TrafficAlerts.ticker.value = ""
        }
        spoken.entries.removeAll { it.value <= time }
        if (time < quietUntil) return
        val best = matches.firstOrNull { it.canSpeak(hereVoice) && it.ids.none { id -> id in spoken } } ?: return
        if (announce(best.message)) {
            best.ids.forEach { spoken[it] = time + 900000 }
            quietUntil = time + 15000
        }
    }
}
