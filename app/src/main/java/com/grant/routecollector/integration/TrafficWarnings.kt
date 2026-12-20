package com.grant.routecollector.integration

import kotlin.math.sin

// A flow request describes the segment at the sampled position, not a posted
// limit or the entire corridor. Only report it while still on that segment.
internal fun flowWarning(segment: TomTomTraffic.Segment, here: Fix, heading: Float,
    road: String, now: Long, sampledAt: Long): Match? {
    if (now - sampledAt !in 0..90 || road.isBlank() || !heading.isFinite()) return null
    val f = segment.flow
    if (!f.confidence.isFinite() || f.confidence < 0.75 || f.freeFlowKph < 25 ||
        f.currentKph < 0 || f.currentKph >= f.freeFlowKph ||
        f.freeFlowKph - f.currentKph < 20 || f.currentKph * 2 > f.freeFlowKph) return null
    val match = matchTrafficSegment(segment.points, TrafficPoint(here.lat, here.lon), heading) ?: return null
    if (match.distanceMetres > 20 || (match.headingDifference ?: 360.0) > 25) return null
    val description = "Heavy slowdown estimated at ${f.currentKph} kilometres per hour, normally ${f.freeFlowKph}"
    return Match(Report(road, match.segmentBearing, emptyList(), description, 4,
        sampledAt + 90, "flow:" + (segment.openLr ?: road)), 0.0)
}

// A line can cross our bearing or curve back on itself. Check the local tangent at
// each candidate vertex. Ontario surfaces apply in both directions, TomTom lines
// follow traffic. Never infer direction from an undirected surface's vertex order.
internal fun Report.forwardDistance(here: Fix, heading: Double): Double? {
    if (!heading.isFinite() || heading !in 0.0..360.0) return null
    var nearest = Double.POSITIVE_INFINITY
    for ((i, point) in points.withIndex()) {
        val (distance, bearing) = here.vector(point)
        if (distance !in 40.0..10000.0 || distance >= nearest) continue
        val error = TrafficReports.delta(heading, bearing)
        if (error > 15 || distance * sin(Math.toRadians(error)) > 180) continue
        if (points.size > 1) {
            val j = i.coerceAtMost(points.lastIndex - 1)
            val (length, tangent) = points[j].vector(points[j + 1])
            val deviation = TrafficReports.delta(heading, tangent)
            if (length < 1 || (deviation > 40 && (direction != null || deviation < 140))) continue
        }
        nearest = distance
    }
    return nearest.takeIf { it.isFinite() }
}
