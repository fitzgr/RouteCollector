package com.grant.routecollector.integration

import android.content.Context
import android.location.Location
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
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
    @Synchronized private fun encryptionKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }
    fun key(c: Context): String = runCatching {
        val parts = prefs(c).getString("encrypted_key", "").orEmpty().split(':')
        if (parts.size != 2) return@runCatching ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrDefault("")
    fun saveKey(c: Context, value: String): Boolean = runCatching {
        if (value.isBlank()) return@runCatching prefs(c).edit().remove("encrypted_key").putBoolean("enabled", false).commit()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        val encoded = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        prefs(c).edit().putString("encrypted_key", encoded).putBoolean("enabled", false).commit()
    }.getOrDefault(false)

    data class Hazard(val id: String, val road: String, val kind: String, val metres: Double)
    data class Result(val count: Int, val source: String, val hazards: List<Hazard>)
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
        val age = runCatching { java.time.Duration.between(Instant.parse(source), Instant.now()).seconds }.getOrNull()
        val results = body.getJSONArray("results")
        val hazards = mutableListOf<Hazard>()
        if (age == null || age !in -60..600 || heading == null || !heading.isFinite() || road.isNullOrBlank())
            return Result(results.length(), source, hazards)
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val loc = item.optJSONObject("location") ?: continue
            val name = loc.optString("description")
            if (normalizeRoad(name).isBlank() || normalizeRoad(name) != normalizeRoad(road)) continue
            val incident = item.optJSONObject("incidentDetails")
            val flow = item.optJSONObject("currentFlow")
            val kind = if (endpoint == "incidents") {
                val type = incident?.optString("type")?.lowercase(java.util.Locale.ROOT).orEmpty()
                if (incident?.optString("status")?.equals("inactive", true) == true) continue
                when {
                    incident?.optBoolean("roadClosed", false) == true || type == "roadclosure" -> "Reported road closure"
                    type == "accident" -> "Reported accident"
                    else -> continue
                }
            } else {
                if (flow == null || flow.optDouble("confidence", 0.0) < 0.7) continue
                val jam = flow.optDouble("jamFactor")
                val speed = flow.optDouble("speed")
                if (jam >= 9.0 && speed in 0.0..2.8) "Very slow traffic" else continue
            }
            val links = loc.optJSONObject("shape")?.optJSONArray("links") ?: continue
            var nearest = Double.POSITIVE_INFINITY
            for (j in 0 until links.length()) {
                val pts = links.optJSONObject(j)?.optJSONArray("points") ?: continue
                for (k in 0 until pts.length() - 1) {
                    val p = pts.optJSONObject(k) ?: continue
                    val q = pts.optJSONObject(k+1) ?: continue
                    val a = TrafficPoint(p.optDouble("lat"), p.optDouble("lng"))
                    val b = TrafficPoint(q.optDouble("lat"), q.optDouble("lng"))
                    if (listOf(a,b).any { it.lat !in -90.0..90.0 || it.lon !in -180.0..180.0 }) continue
                    val d = aheadDistance(lat, lon, heading.toDouble(), a, b, radius)
                    if (d != null) nearest = min(nearest, d)
                }
            }
            if (nearest.isFinite()) {
                val id = incident?.optString("originalId")?.takeIf { it.isNotBlank() } ?: "$kind:$name"
                hazards += Hazard(id, name, kind, nearest)
            }
        }
        return Result(results.length(), source, hazards.sortedBy { it.metres })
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

internal class HereTrafficMonitor(private val context: Context, private val scope: CoroutineScope, private val speak: (String)->Unit) {
    private var job: Job? = null
    private val next = mutableMapOf<String,Long>()
    private val failures = mutableMapOf<String,Int>()
    private val announced = mutableMapOf<String,Long>()
    private val details = mutableMapOf<String,String>()
    private var activeHazard = false
    private var generation = 0
    fun reset() {
        generation++; job?.cancel(); job = null; next.clear(); failures.clear(); announced.clear(); details.clear(); activeHazard = false
        HereTraffic.status.value = if (HereTraffic.config(context).enabled) "Waiting for drive" else "Off"
        HereTraffic.detail.value = "No live data"
    }
    fun poll(location: Location, heading: Float?, road: String?) {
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
                try {
                    val r = withContext(Dispatchers.IO) { HereTraffic.fetch(context, endpoint, position, heading, road, cfg.radius) }
                    if (epoch != generation || !HereTraffic.config(context).enabled) return@launch
                    failures[endpoint] = 0
                    val hazard = r.hazards.firstOrNull()
                    if (hazard != null) activeHazard = true
                    else if (endpoint == "flow") activeHazard = false
                    details[endpoint] = "$endpoint: ${r.count} results; source ${r.source.ifBlank { "unknown" }}" +
                        (hazard?.let { "; possible ${it.kind.lowercase()} ahead (~${(it.metres/1000).let { d -> "%.1f".format(java.util.Locale.CANADA,d) }} km)" } ?: "")
                    HereTraffic.detail.value = details.values.joinToString("\n")
                    HereTraffic.status.value = "Live response received"
                    if (hazard != null && cfg.voice && HereTraffic.config(context).voice &&
                        now - (announced[hazard.id] ?: -1_000_000L) >= 300_000L) {
                        announced[hazard.id] = now
                        speak("HERE advisory. Possible ${hazard.kind.lowercase()} ahead on your road. Be prepared to slow safely.")
                    }
                    val u = ApiBudget.usage(context, HereTraffic.PROVIDER)
                    val ratio = u.total.toDouble() / cfg.monthly.coerceAtLeast(1)
                    val normal = if (endpoint == "flow") (if (activeHazard) 60L else if (position.speed < 20f) 180L else 120L) else (if (activeHazard) 120L else 300L)
                    val multiplier = if (ratio >= .85) 4 else if (ratio >= .75) 2 else 1
                    next[endpoint] = SystemClock.elapsedRealtime() + normal * multiplier * 1000
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (epoch != generation) return@launch
                    details.remove(endpoint)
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
