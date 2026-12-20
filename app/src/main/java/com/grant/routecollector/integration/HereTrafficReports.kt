package com.grant.routecollector.integration

import org.json.JSONObject
import java.time.Instant
import kotlin.math.min
import kotlin.math.roundToInt

/** Converts HERE v7 directed shape links into the shared, expiring traffic reports.
 *  Deliberately does not infer road identity from arbitrary descriptions or join disjoint links. */
internal object HereTrafficReports {
    private fun timestamp(s: String): Long? = runCatching { Instant.parse(s).epochSecond }.getOrNull()
    fun parse(body: JSONObject, endpoint: String, now: Long, radius: Double): List<Report> {
        if (endpoint !in setOf("flow", "incidents") || !radius.isFinite() || radius <= 0) return emptyList()
        val sourceTime = timestamp(body.optString("sourceUpdated")) ?: return emptyList()
        if (now - sourceTime !in -60..600) return emptyList()
        val rows = body.optJSONArray("results") ?: return emptyList()
        return (0 until rows.length()).flatMap { i ->
            runCatching { item(rows.getJSONObject(i), endpoint, now, sourceTime, radius.coerceAtMost(10000.0)) }
                .getOrDefault(emptyList())
        }
    }

    private fun item(row: JSONObject, endpoint: String, now: Long, sourceTime: Long, radius: Double): List<Report> {
        val loc = row.optJSONObject("location") ?: return emptyList()
        val road = loc.optString("description").trim()
        if (road.isBlank()) return emptyList()
        val links = loc.optJSONObject("shape")?.optJSONArray("links") ?: return emptyList()
        var expires = min(sourceTime + 600, now + if (endpoint == "flow") 180 else 360)
        var detail = ""
        val id: String?
        val kind: String
        val priority: Int
        if (endpoint == "incidents") {
            val d = row.optJSONObject("incidentDetails") ?: return emptyList()
            if (d.optString("status").equals("inactive", true)) return emptyList()
            val start = d.optString("startTime").takeIf { it.isNotBlank() && it != "null" }
            val end = d.optString("endTime").takeIf { it.isNotBlank() && it != "null" }
            if (start != null && (timestamp(start) ?: return emptyList()) > now) return emptyList()
            if (end != null) expires = min(expires, timestamp(end) ?: return emptyList())
            id = d.optString("originalId").takeIf { it.isNotBlank() && it != "null" }
                ?: d.optString("id").takeIf { it.isNotBlank() && it != "null" }
            val type = d.optString("type").lowercase(java.util.Locale.ROOT)
            val label = when {
                d.optBoolean("roadClosed") || type == "roadclosure" -> "Road closed" to 5
                type == "accident" -> "Collision reported" to 4
                type == "construction" -> "Road work" to 1
                type == "congestion" -> "Congestion" to 2
                type == "disabledvehicle" -> "Disabled vehicle reported" to 4
                type == "roadhazard" -> "Road hazard reported" to 4
                type == "weather" -> "Weather-related road hazard reported" to 3
                type == "lanerestriction" -> "Lane restriction reported" to 3
                type == "plannedevent" || type == "masstransit" -> "Traffic disruption reported" to 1
                else -> return emptyList()
            }
            kind = label.first
            priority = label.second
        } else {
            id = null
            val f = row.optJSONObject("currentFlow") ?: return emptyList()
            val confidence = f.optDouble("confidence")
            val jam = f.optDouble("jamFactor")
            val kph = f.optDouble("speed") * 3.6
            val normal = f.optDouble("freeFlow") * 3.6
            if (!confidence.isFinite() || confidence !in 0.7..1.0 || !jam.isFinite() || jam !in 7.0..10.0 ||
                !kph.isFinite() || kph !in 0.0..200.0 || !normal.isFinite() || normal !in 1.0..200.0 ||
                !(normal - kph >= 20 && kph <= normal * .5 || jam >= 9 && kph <= 10)) return emptyList()
            if (f.optString("traversability").equals("closed", true)) return emptyList()
            kind = "Congestion"
            priority = 4
            detail = "Estimated ${kph.roundToInt()} kilometres per hour, normally ${normal.roundToInt()}"
        }
        if (expires <= now) return emptyList()
        return (0 until links.length()).mapNotNull { j ->
            val vertices = links.optJSONObject(j)?.optJSONArray("points") ?: return@mapNotNull null
            if (vertices.length() < 2) return@mapNotNull null
            val points = (0 until vertices.length()).map { k ->
                val p = vertices.optJSONObject(k) ?: return@mapNotNull null
                val fix = Fix(p.optDouble("lat"), p.optDouble("lng"))
                if (fix.lat !in -90.0..90.0 || fix.lon !in -180.0..180.0) return@mapNotNull null
                fix
            }
            val (length,bearing) = points.first().vector(points.last())
            if (length < 1.0) return@mapNotNull null
            val stableId = id ?: "$kind:$road:${points.first()}:${points.last()}"
            Report(road, bearing, points, kind, priority, expires, "here:$endpoint:$stableId", detail, radius)
        }
    }
}
