package com.grant.routecollector.integration

import kotlin.math.*
import org.json.JSONArray
import org.json.JSONObject

internal data class Fix(val lat: Double, val lon: Double) {
    fun vector(p: Fix): Pair<Double, Double> {
        val x = (p.lon - lon) * 111320 * cos(Math.toRadians(lat))
        val y = (p.lat - lat) * 111132
        return hypot(x,y) to (Math.toDegrees(atan2(x,y)) + 360) % 360
    }
}

internal data class Report(val road: String, val direction: Double?, val points: List<Fix>,
    val kind: String, val priority: Int, val expires: Long, val id: String,
    val detail: String = "", val maxDistanceMetres: Double = 10000.0) {
    val provider get() = when {
        id.startsWith("here:") -> "HERE"
        id.startsWith("tt:") || id.startsWith("flow:") -> "TomTom"
        id.startsWith("on:") || id.startsWith("surface:") -> "Ontario 511"
        else -> "Traffic"
    }
}
internal data class Match(val report: Report, val metres: Double,
    val sources: Set<String> = setOf(report.provider), val ids: Set<String> = setOf(report.id)) {
    val message get() = (if (metres == 0.0) report.kind + " on the current road" else report.kind + " on " + report.road + ", " +
        when {
            metres < 500 -> "within 500 metres"
            metres <= 1000 -> "within one kilometre"
            else -> "within " + ceil(metres / 1000).toInt() + " kilometres"
        }) + if (report.detail.isBlank()) "" else ". " + report.detail
    val tickerMessage get() = sources.joinToString(" + ") + ": " + message
    fun canSpeak(hereVoice: Boolean) = hereVoice || sources.any { it != "HERE" }
}

internal object TrafficReports {
    private val highway = Regex("""^(?:on|ontario|highway|hwy)[ -]*(?=\d)""")
    fun road(value: String) = value.trim().lowercase().replace(highway, "")
    fun delta(a: Double, b: Double) = abs((a - b + 540) % 360 - 180)

    fun matches(reports: List<Report>, roads: Set<String>, here: Fix, heading: Double, now: Long): List<Match> {
        val result = mutableListOf<Match>()
        reports.mapNotNull { r ->
            if (r.expires <= now || r.road.isBlank() || road(r.road) !in roads ||
                (r.direction != null && delta(heading, r.direction) > 40)) return@mapNotNull null
            val distance = r.forwardDistance(here, heading)?.takeIf { it <= r.maxDistanceMetres }
                ?: return@mapNotNull null
            Match(r, distance)
        }.sortedWith(compareByDescending<Match> { it.report.priority }.thenBy { it.metres }).forEach { m ->
            val index = result.indexOfFirst { it.report.id == m.report.id ||
                (it.report.kind == m.report.kind && abs(it.metres - m.metres) < 350) }
            if (index < 0) result += m
            else {
                val existing = result[index]
                val report = if (existing.report.detail.isBlank() && m.report.detail.isNotBlank())
                    existing.report.copy(detail = m.report.detail) else existing.report
                result[index] = existing.copy(report = report, sources = existing.sources + m.sources,
                    ids = existing.ids + m.ids)
            }
        }
        return result
    }

    private fun decode(value: String): List<Fix> {
        var i = 0
        fun component(): Int {
            var bits = 0
            var shift = 0
            do {
                val n = value[i++].code - 63
                require(n in 0..63 && shift <= 25)
                bits = bits or ((n and 31) shl shift)
                shift += 5
            } while (n >= 32)
            return (bits ushr 1) xor -(bits and 1)
        }
        var lat = 0
        var lon = 0
        return buildList {
            while (i < value.length) {
                lat += component()
                lon += component()
                add(Fix(lat / 1e5, lon / 1e5))
            }
        }
    }

    // Alerts lack geometry. Keep them out of the driving match and speech paths.
    fun regionalNotice(o: JSONObject, now: Long): String? {
        val updated = o.optLong("LastUpdated")
        val start = o.optLong("StartTime")
        if (start !in 1..now || updated !in (now - 86400)..now || o.optLong("EndTime") <= now) return null
        return o.optString("Message").trim().takeIf { it.isNotEmpty() }
    }

    fun ontario(o: JSONObject, conditions: Boolean, now: Long): Report? {
        val updated = o.optLong("LastUpdated")
        val end = o.optLong("PlannedEndDate").takeIf { it > 0 } ?: Long.MAX_VALUE
        val expires = min(end, updated + if (conditions) 21600 else 86400)
        if (updated <= 0 || updated > now || expires <= now || o.optLong("StartDate") > now ||
            !o.isNull("RecurrenceSchedules") && o.optString("RecurrenceSchedules") !in listOf("", "[]")) return null
        val name = o.optString("RoadwayName")
        if (conditions) {
            val surface = o.optString("Condition").lowercase()
            val hazard = when {
                o.optString("Visibility").lowercase() in setOf("poor", "nil", "zero") -> "poor visibility"
                o.optString("Drifting").equals("yes", true) -> "drifting snow"
                else -> Regex("""\b(ice|icy|snow covered|snow packed|slush|drifting snow|flooded|black ice)\b""")
                .find(surface)?.value ?: return null
            }
            val lines = o.optJSONArray("EncodedPolyline") ?: JSONArray().put(o.getString("EncodedPolyline"))
            val points = (0 until lines.length()).flatMap { decode(lines.getString(it)) }
            return Report(name, null, points, "Road conditions reported, $hazard", 3, expires,
                "surface:$name:" + o.optString("LocationDescription"))
        }
        val direction = when (o.optString("DirectionOfTravel").lowercase()) {
            "northbound" -> 0.0
            "eastbound" -> 90.0
            "southbound" -> 180.0
            "westbound" -> 270.0
            "all directions", "both directions" -> null
            else -> return null
        }
        val (kind, rank) = when {
            o.optBoolean("IsFullClosure") -> "Road closed" to 5
            o.optString("EventType").equals("roadwork", true) -> "Road work" to 1
            o.optString("EventSubType").contains("collision", true) ||
                o.optString("EventSubType").contains("accident", true) -> "Collision reported" to 4
            else -> "Traffic incident" to 4
        }
        return Report(name, direction, listOf(Fix(o.getDouble("Latitude"), o.getDouble("Longitude"))),
            kind, rank, expires, "on:" + o.get("ID"))
    }

    fun tomtom(o: JSONObject, now: Long): Report? {
        val p = o.getJSONObject("properties")
        if (!p.isNull("startTime") && java.time.Instant.parse(p.getString("startTime")).epochSecond > now) return null
        if (p.optString("timeValidity", "present") != "present") return null
        val roads = p.getJSONArray("roadNumbers")
        if (roads.length() != 1) return null
        val line = o.getJSONObject("geometry")
        if (line.getString("type") != "LineString") return null
        val coords = line.getJSONArray("coordinates")
        val points = (0 until coords.length()).map {
            val pt = coords.getJSONArray(it)
            Fix(pt.getDouble(1), pt.getDouble(0))
        }
        val (length, bearing) = points.first().vector(points.last())
        if (length < 30) return null
        val (kind, rank) = when (p.getInt("iconCategory")) {
            8 -> "Road closed" to 5
            1 -> "Collision reported" to 4
            7 -> "Lane restriction reported" to 3
            11 -> "Weather-related road hazard reported" to 3
            14 -> "Disabled vehicle reported" to 4
            6 -> "Congestion" to 2
            9 -> "Road work" to 1
            else -> return null
        }
        val end = if (p.isNull("endTime")) now + 120 else java.time.Instant.parse(p.getString("endTime")).epochSecond
        return Report(roads.getString(0), bearing, points, kind, rank, end, "tt:" + p.getString("id"))
    }
}
