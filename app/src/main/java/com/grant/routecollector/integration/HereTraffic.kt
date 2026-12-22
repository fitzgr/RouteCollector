package com.grant.routecollector.integration

import android.content.Context
import android.location.Location
import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal object HereTraffic {
    const val PROVIDER = "here"
    private const val ALIAS = "drivebuddy_here_traffic_v1"
    data class Config(val enabled: Boolean, val flow: Boolean, val incidents: Boolean,
        val monthly: Int, val daily: Int, val percent: Int, val radius: Int, val voice: Boolean)
    private fun prefs(c: Context) = c.getSharedPreferences("drivebuddy_here_traffic", Context.MODE_PRIVATE)
    val status = MutableStateFlow("Off")
    val detail = MutableStateFlow("No live data")
    val revision = MutableStateFlow(0)
    fun config(c: Context): Config = prefs(c).let {
        Config(it.getBoolean("enabled", false), it.getBoolean("flow", true),
            it.getBoolean("incidents", true), it.getInt("monthly", 0), it.getInt("daily", 0),
            it.getInt("percent", 90), it.getInt("radius", 5), it.getBoolean("voice", true))
    }
    fun save(c: Context, v: Config) {
        prefs(c).edit().putBoolean("enabled", v.enabled).putBoolean("flow", v.flow)
            .putBoolean("incidents", v.incidents).putInt("monthly", v.monthly)
            .putInt("daily", v.daily).putInt("percent", v.percent).putInt("radius", v.radius)
            .putBoolean("voice", v.voice).commit()
        revision.value++
        if (!v.enabled) { status.value = "Off"; detail.value = "No live data" }
    }
    private val vault = TrafficKey(ALIAS, "drivebuddy_here_traffic")
    fun key(c: Context) = vault.key(c)
    fun saveKey(c: Context, value: String) = vault.saveKey(c, value).also { if (it) revision.value++ }

    data class Hazard(val id: String, val road: String, val kind: String, val metres: Double)
    data class Result(val count: Int, val source: String, val hazards: List<Hazard>, val reports: List<Report>)
    class HttpFailure(val code: Int): Exception("HERE HTTP " + code)
    class BudgetBlocked: Exception("Local request budget reached or not configured")
    fun error(e: Exception): String = when(e) {
        is HttpFailure -> "HERE HTTP " + e.code
        is BudgetBlocked -> "Budget paused"
        else -> e.javaClass.simpleName
    }
    fun fetch(c: Context, endpoint: String, location: Location, heading: Float?, road: String?, radius: Int, test: Boolean = false): Result {
        require(endpoint == "flow" || endpoint == "incidents")
        val cfg = config(c)
        val key = key(c)
        require(key.isNotBlank())
        if (!test && (!cfg.enabled || (endpoint == "flow" && !cfg.flow) || (endpoint == "incidents" && !cfg.incidents))) throw CancellationException()
        if (!ApiBudget.reserve(c, PROVIDER, endpoint, cfg.monthly, cfg.daily, cfg.percent)) throw BudgetBlocked()
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val region = enc("circle:${location.latitude},${location.longitude};r=${radius * 1000}")
        val url = URL("https://data.traffic.hereapi.com/v7/$endpoint?in=$region&locationReferencing=shape&apiKey=${enc(key)}" +
            if (endpoint == "flow") "&minJamFactor=7" else "")
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 10000
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            if (code != 200) throw HttpFailure(code)
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return parse(JSONObject(body), endpoint, location.latitude, location.longitude, heading, road, radius * 1000.0)
        } finally { connection.disconnect() }
    }
    internal fun normalizeRoad(s: String) = s.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()
    internal fun parse(body: JSONObject, endpoint: String, lat: Double, lon: Double, heading: Float?, road: String?, radius: Double): Result {
        val source = body.optString("sourceUpdated")
        val results = body.getJSONArray("results")
        val now = Instant.now().epochSecond
        val reports = HereTrafficReports.parse(body, endpoint, now, radius)
        val hazards = if (heading == null || !heading.isFinite() || road.isNullOrBlank()) emptyList()
        else TrafficReports.matches(reports, setOf(TrafficReports.road(road)), Fix(lat, lon), heading.toDouble(), now)
            .map { Hazard(it.report.id, it.report.road, it.report.kind, it.metres) }
        return Result(results.length(), source, hazards, reports)
    }
    /** Straight-ahead approximation, NOT road-network matching. Reject opposite direction and off-axis geometry. */
    internal fun aheadDistance(lat: Double, lon: Double, heading: Double, a: TrafficPoint, b: TrafficPoint, radius: Double): Double? {
        val scale = 111195.0
        fun east(p: TrafficPoint) = ((p.lon - lon + 540) % 360 - 180) * scale * cos(Math.toRadians(lat))
        fun north(p: TrafficPoint) = (p.lat - lat) * scale
        val ax = east(a); val ay = north(a); val bx = east(b); val by = north(b)
        val dx = bx - ax; val dy = by - ay
        val len2 = dx*dx + dy*dy
        if (len2 < 1) return null
        val bearing = (Math.toDegrees(atan2(dx,dy)) + 360) % 360
        if (abs((bearing - heading + 540) % 360 - 180) > 35) return null
        val h = Math.toRadians(heading)
        val t = (-(ax*dx+ay*dy)/len2).coerceIn(0.0,1.0)
        val x = ax+t*dx; val y = ay+t*dy
        val forward = x*sin(h)+y*cos(h)
        val lateral = abs(x*cos(h)-y*sin(h))
        if (forward < 100 || hypot(x,y) > radius || lateral > min(100.0, forward*0.12)) return null
        return hypot(x,y)
    }
}

internal class HereTrafficMonitor(private val context: Context, private val scope: CoroutineScope) {
    private var job: Job? = null
    private val next = mutableMapOf<String,Long>()
    private val failures = mutableMapOf<String,Int>()
    private val reportsByEndpoint = mutableMapOf<String,List<Report>>()
    private var configuredRevision = -1
    fun currentReports(): List<Report> {
        val cfg = HereTraffic.config(context)
        if (!cfg.enabled || configuredRevision != HereTraffic.revision.value) return emptyList()
        val now = System.currentTimeMillis()/1000
        return reportsByEndpoint.filterKeys { (it == "flow" && cfg.flow) || (it == "incidents" && cfg.incidents) }
            .values.flatten().filter { it.expires > now }
    }
    private val details = mutableMapOf<String,String>()
    private var activeHazard = false
    private var generation = 0
    fun reset() {
        generation++; job?.cancel(); job = null; next.clear(); failures.clear(); reportsByEndpoint.clear(); details.clear(); activeHazard = false
        configuredRevision = HereTraffic.revision.value
        HereTraffic.status.value = if (HereTraffic.config(context).enabled) "Waiting for drive" else "Off"
        HereTraffic.detail.value = "No live data"
    }
    fun poll(location: Location, heading: Float?, road: String?) {
        if (configuredRevision != HereTraffic.revision.value) reset()
        val cfg = HereTraffic.config(context)
        if (!cfg.enabled) { if (job != null || next.isNotEmpty()) reset(); return }
        if (!location.hasSpeed() || location.speed < 2.8f || !location.hasAccuracy() || location.accuracy > 40f) return
        if (job?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        val endpoints = listOf("incidents" to cfg.incidents, "flow" to cfg.flow).filter { it.second && now >= (next[it.first] ?: 0L) }
        if (endpoints.isEmpty()) return
        val position = Location(location)
        val epoch = generation
        job = scope.launch(Dispatchers.Main.immediate) {
            for ((endpoint, _) in endpoints) {
                if (epoch != generation || !HereTraffic.config(context).enabled) return@launch
                val api = if (endpoint == "flow") TrafficApiEndpoint.HERE_FLOW else TrafficApiEndpoint.HERE_INCIDENTS
                val ticket = TrafficApiDiagnostics.begin(api)
                try {
                    val r = withContext(Dispatchers.IO) { HereTraffic.fetch(context, endpoint, position, heading, road, cfg.radius) }
                    if (epoch != generation || !HereTraffic.config(context).enabled) return@launch
                    TrafficApiDiagnostics.finish(ticket, "OK ${r.count}",
                        "HTTP 200; ${r.count} records received; ${r.reports.size} usable reports; ${r.hazards.size} possible ahead")
                    failures[endpoint] = 0
                    reportsByEndpoint[endpoint] = r.reports
                    val hazard = r.hazards.firstOrNull()
                    if (hazard != null) activeHazard = true
                    else if (endpoint == "flow") activeHazard = false
                    details[endpoint] = "$endpoint: ${r.count} results; source ${r.source.ifBlank { "unknown" }}" +
                        (hazard?.let { "; possible ${it.kind.lowercase()} ahead (~${(it.metres/1000).let { d -> "%.1f".format(java.util.Locale.CANADA,d) }} km)" } ?: "")
                    HereTraffic.detail.value = details.values.joinToString("\n")
                    HereTraffic.status.value = "Live response received"
                    val u = ApiBudget.usage(context, HereTraffic.PROVIDER)
                    val ratio = u.total.toDouble() / cfg.monthly.coerceAtLeast(1)
                    val normal = if (endpoint == "flow") (if (activeHazard) 60L else if (position.speed < 20f) 180L else 120L) else (if (activeHazard) 120L else 300L)
                    val multiplier = if (ratio >= .85) 4 else if (ratio >= .75) 2 else 1
                    next[endpoint] = SystemClock.elapsedRealtime() + normal * multiplier * 1000
                } catch (e: CancellationException) {
                    TrafficApiDiagnostics.finish(ticket, "Cancelled", "Check cancelled")
                    throw e
                }
                catch (e: Exception) {
                    if (epoch != generation) return@launch
                    val reason = HereTraffic.error(e)
                    TrafficApiDiagnostics.finish(ticket, when (e) {
                        is HereTraffic.BudgetBlocked -> "Budget paused"
                        is HereTraffic.HttpFailure -> "HTTP ${e.code}"
                        else -> "Failed"
                    }, reason)
                    reportsByEndpoint.remove(endpoint)
                    details[endpoint] = "$endpoint: " + HereTraffic.error(e)
                    HereTraffic.detail.value = details.values.joinToString("\n").ifBlank { "No current data" }
                    HereTraffic.status.value = HereTraffic.error(e)
                    val n = ((failures[endpoint] ?: 0) + 1).coerceAtMost(6)
                    failures[endpoint] = n
                    val delay = if (e is HereTraffic.BudgetBlocked || e is HereTraffic.HttpFailure && e.code in listOf(401,403,429)) 900L else (30L shl n).coerceAtMost(900L)
                    next[endpoint] = SystemClock.elapsedRealtime() + delay * 1000
                    if (e is HereTraffic.BudgetBlocked) return@launch
                }
            }
        }
    }
}
