package com.grant.routecollector.map

import com.grant.routecollector.data.MarkerEntity
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.cos
import kotlin.math.hypot

/** Map matching uses actual connected OSM ways, not road-name equality or straight-line
 * distance to a speed sign. Road geometry is an advisory cache; observations stay in Room.
 */
internal class PermanentRoadSpeedResolver {
    private data class Road(val way: RoadChain.Way, val tag: String?, val value: String?)
    private data class Snapshot(val lat: Double, val lon: Double, val local: List<Road>, val chain: RoadChain?, val fetchedAt: Long)
    data class Match(val wayId: Long, val observation: PermanentSpeedZones.Observation?)
    @Volatile private var snapshot: Snapshot? = null

    fun clear() { snapshot = null }

    /** Called on the existing IO road lookup cadence, never on the UI thread. */
    fun refresh(lat: Double, lon: Double, heading: Double?) {
        val old = snapshot
        val now = System.currentTimeMillis()
        val local = if (old != null && distance(lat, lon, old.lat, old.lon) < 450 && now - old.fetchedAt < 300_000) old
            else {
                val roads = query("way(around:900,$lat,$lon)") ?: return
                Snapshot(lat, lon, roads, old?.chain, now)
            }
        val road = nearest(local.local, lat, lon, heading)
        if (road == null) { snapshot = local.copy(chain = null); return }
        if (local.chain?.containsWay(road.way.id) == true) { snapshot = local; return }
        // A bounded exact-tag query obtains the whole connected named road in the region.
        // Unnamed roads are intentionally restricted to their specific OSM way.
        val ways = if (road.tag == null || road.value == null) listOf(road)
            else query("way(around:50000,$lat,$lon)[${road.tag}=\"${escape(road.value)}\"]")
        val chain = ways?.let { RoadChain.connected(it.map { item -> item.way }, road.way.id) }
        snapshot = local.copy(chain = chain)
    }

    fun match(lat: Double, lon: Double, heading: Double?, markers: List<MarkerEntity>): Match? {
        val map = snapshot ?: return null
        if (distance(lat, lon, map.lat, map.lon) > 700 || System.currentTimeMillis() - map.fetchedAt > 300_000) return null
        val road = nearest(map.local, lat, lon, heading) ?: return null
        val chain = map.chain ?: return null
        if (!chain.containsWay(road.way.id)) return null
        val current = chain.project(lat, lon, heading, 25.0) ?: return null
        val observations = markers.mapNotNull { marker ->
            if (marker.kind != "speed" || marker.note.contains("edited segment")) return@mapNotNull null
            val speed = Regex("""(?i)\bSpeed limit (\d+)\b""").find(marker.note)?.groupValues?.get(1)?.toIntOrNull()
                ?.takeIf { it in 20..120 } ?: return@mapNotNull null
            val knownWay = Regex("""\broadWay=(\d+)\b""").find(marker.note)?.groupValues?.get(1)?.toLongOrNull()
            if (knownWay != null && !chain.containsWay(knownWay)) return@mapNotNull null
            val bearing = Regex("""\bbearing=(-?\d+)""").find(marker.note)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it >= 0 && it <= 360 }?.let { it % 360 }
            // A legacy observation near an intersecting road needs heading agreement
            // and unambiguous local matching when its competing geometry is available.
            if (distance(marker.latitude, marker.longitude, map.lat, map.lon) < 700) {
                val markerRoad = nearest(map.local, marker.latitude, marker.longitude, bearing) ?: return@mapNotNull null
                if (!chain.containsWay(markerRoad.way.id)) return@mapNotNull null
            }
            val projection = chain.project(marker.latitude, marker.longitude, bearing, if (knownWay == null) 14.0 else 25.0) ?: return@mapNotNull null
            PermanentSpeedZones.Observation(marker.id, marker.timestamp, projection.metres, speed, projection.direction(bearing))
        }
        return Match(road.way.id, PermanentSpeedZones.at(observations, current.metres))
    }

    private fun nearest(roads: List<Road>, lat: Double, lon: Double, heading: Double?): Road? {
        val candidates = roads.mapNotNull { road -> RoadChain.projectWay(road.way, lat, lon, heading, 25.0)?.let { road to it.distance } }
        val best = candidates.minByOrNull { it.second } ?: return null
        if (candidates.any { it.first.way.key != best.first.way.key && it.second <= best.second + 8 }) return null
        return best.first
    }

    private fun query(selector: String): List<Road>? {
        val request = "[out:json][timeout:12];$selector[highway][highway!~\"^(footway|path|cycleway|steps|pedestrian|bridleway|construction|proposed|track)$\"];out body geom;"
        val url = URL("https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(request, Charsets.UTF_8.name()))
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 15000
            setRequestProperty("User-Agent", "RouteCollector/0.1 Android permanent road mapping")
        }
        return try {
            if (connection.responseCode !in 200..299) return null
            val root = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            if (root.has("remark")) return null // Never use a partially timed-out Overpass result.
            val elements = root.getJSONArray("elements")
            buildList {
                for (i in 0 until elements.length()) {
                    val item = elements.getJSONObject(i)
                    val tags = item.optJSONObject("tags") ?: continue
                    val id = item.optLong("id")
                    if (id <= 0 || item.optString("type") != "way") continue
                    val highway = tags.optString("highway")
                    val ref = tags.optString("ref").takeIf { it.isNotBlank() }
                    val name = tags.optString("name").takeIf { it.isNotBlank() }
                    val tag = if (highway.endsWith("_link")) null else if (ref != null) "ref" else if (name != null) "name" else null
                    val value = when (tag) { "ref" -> ref; "name" -> name; else -> null }
                    val key = if (tag == null) "way:$id" else "$tag:$value"
                    val geometry = item.optJSONArray("geometry") ?: continue
                    val nodes = item.optJSONArray("nodes") ?: continue
                    if (geometry.length() != nodes.length() || nodes.length() < 2) continue
                    val points = (0 until nodes.length()).map { j ->
                        val point = geometry.getJSONObject(j)
                        RoadChain.Node(nodes.getLong(j), point.getDouble("lat"), point.getDouble("lon"))
                    }
                    add(Road(RoadChain.Way(id, key, points), tag, value))
                }
            }
        } catch (_: Exception) { null } finally { connection.disconnect() }
    }

    private fun escape(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
    private fun distance(a: Double, b: Double, c: Double, d: Double) =
        hypot((a-c)*111320, (b-d)*111320*cos(Math.toRadians(a)))
}
