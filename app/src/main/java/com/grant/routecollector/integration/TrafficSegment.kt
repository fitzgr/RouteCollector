package com.grant.routecollector.integration

import kotlin.math.*

internal data class TrafficPoint(val lat: Double, val lon: Double)

internal data class TrafficMatch(
    val segmentBearing: Double,
    val distanceMetres: Double,
    val headingDifference: Double?,
) {
    val direction: String?
        get() = if (distanceMetres <= 60 && headingDifference != null && headingDifference <= 45) {
            listOf("NB", "EB", "SB", "WB")[((segmentBearing + 45) / 90).toInt() % 4]
        } else null
}

internal fun matchTrafficSegment(
    points: List<TrafficPoint>, location: TrafficPoint, heading: Float?
): TrafficMatch? {
    val metresPerDegree = 111_195.0
    val longitudeScale = metresPerDegree * cos(Math.toRadians(location.lat))
    fun east(point: TrafficPoint) = ((point.lon - location.lon + 540) % 360 - 180) * longitudeScale
    fun north(point: TrafficPoint) = (point.lat - location.lat) * metresPerDegree

    return points.zipWithNext().mapNotNull { (start, end) ->
        val x = east(start)
        val y = north(start)
        val dx = east(end) - x
        val dy = north(end) - y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared < 1.0) return@mapNotNull null
        val t = (-(x * dx + y * dy) / lengthSquared).coerceIn(0.0, 1.0)
        val bearing = (Math.toDegrees(atan2(dx, dy)) + 360) % 360
        val difference = heading?.takeIf { it.isFinite() }?.let { abs((bearing - it + 540) % 360 - 180) }
        TrafficMatch(bearing, hypot(x + t * dx, y + t * dy), difference)
    }.minByOrNull { it.distanceMetres }
}
