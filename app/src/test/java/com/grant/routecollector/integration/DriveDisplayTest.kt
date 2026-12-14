package com.grant.routecollector.integration

import com.grant.routecollector.data.TrackingState
import com.grant.routecollector.data.recentZoneSeconds
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriveDisplayTest {
    @Test
    fun recentZoneCountdownUsesAnEightSecondDeadline() {
        val timeout = TrackingState.RECENT_ZONE_KEEP_MS
        assertEquals(8, recentZoneSeconds(timeout))
        assertEquals(8, recentZoneSeconds(timeout - 999))
        assertEquals(7, recentZoneSeconds(timeout - 1_000))
        assertEquals(1, recentZoneSeconds(timeout - 7_999))
        assertEquals(0, recentZoneSeconds(timeout - 8_000))
    }

    @Test
    fun keepAllAcknowledgesPendingRowsWithoutClearingLiveZonesOrSpeed() {
        val state = TrackingState
        val originalZones = state.activeZoneKinds.value
        val originalSpeed = state.currentPostedSpeed.value
        val originalRows = state.recentZones.value
        try {
            state.activeZoneKinds.value = setOf("community", "senior")
            state.currentPostedSpeed.value = 80
            state.recentZones.value = listOf(
                com.grant.routecollector.data.RecentZone(1, "community", "Community", keepUntilElapsed = 8000),
                com.grant.routecollector.data.RecentZone(2, "speed", "80 km/h", keepUntilElapsed = 8000)
            )
            state.keepAllRecentZones()
            assertEquals(emptyList<com.grant.routecollector.data.RecentZone>(), state.recentZones.value)
            assertEquals(setOf("community", "senior"), state.activeZoneKinds.value)
            assertEquals(80, state.currentPostedSpeed.value)
        } finally {
            state.activeZoneKinds.value = originalZones
            state.currentPostedSpeed.value = originalSpeed
            state.recentZones.value = originalRows
        }
    }

    @Test
    fun waitsThreeSecondsForCarAtDriveStart() {
        val selector = LiveSpeedSelector(100)
        assertNull(selector.select(3_099, 20f))
        assertEquals(LiveSpeed(20f, SpeedSource.GPS), selector.select(3_100, 20f))
        assertNull(selector.select(3_100, null))
    }

    @Test
    fun validZeroWinsOverGpsAndFreshCarBreaksTheMissingInterval() {
        val selector = LiveSpeedSelector(0)
        selector.observe(sample(10_000, "0"), 10_000, 0)
        assertEquals(LiveSpeed(0f, SpeedSource.CAR), selector.select(100, 25f))
        selector.observe(null, 10_500, 500)
        selector.observe(sample(11_000, "NaN"), 11_000, 1_000)
        assertEquals(SpeedSource.CAR, selector.select(3_499, 30f)?.source)
        selector.observe(sample(13_499, "10"), 13_499, 3_499)
        selector.observe(sample(13_500, "-1"), 13_500, 3_500)
        assertEquals(LiveSpeed(36f, SpeedSource.CAR), selector.select(6_499, 30f))
        assertEquals(LiveSpeed(30f, SpeedSource.GPS), selector.select(6_500, 30f))
        selector.observe(sample(16_501, "0"), 16_501, 6_501)
        assertEquals(LiveSpeed(0f, SpeedSource.CAR), selector.select(6_501, 30f))
    }

    @Test
    fun clusterEstimateChangesDisplayOnlyAndDoesNotLeakIntoGpsFallback() {
        val selector = LiveSpeedSelector(0)
        val sample = DriveBuddyShadowClient.TelemetrySnapshot(10_000, mapOf("vEgo" to "24", "vEgoCluster" to "24.36"))
        selector.observe(sample, 10_000, 0)
        val car = requireNotNull(selector.select(0, 89f))
        assertEquals(86.4f, car.kph, 0.001f)
        assertEquals(88, car.displayKph)
        assertEquals("CAR EST", car.displaySource)
        selector.observe(sample.copy(capturedAtMs = 10_001, fields = mapOf("vEgo" to "24", "vEgoCluster" to "0")), 10_001, 1)
        assertEquals("CAR", selector.select(1, 89f)?.displaySource)
        assertEquals(86, selector.select(1, 89f)?.displayKph)
        assertEquals(89, selector.select(5_503, 88.7f)?.displayKph)
        assertEquals("GPS", selector.select(5_503, 88.7f)?.displaySource)
    }

    @Test
    fun stalledRequestsAgeOutWithoutWaitingForNetworkAndStaleSamplesDoNotResetTimer() {
        val selector = LiveSpeedSelector(0)
        selector.observe(sample(10_000, "5"), 12_000, 100)
        assertEquals(SpeedSource.CAR, selector.select(3_600, 20f)?.source)
        selector.observe(sample(10_000, "5"), 15_500, 3_600)
        assertEquals(SpeedSource.GPS, selector.select(3_601, 20f)?.source)
    }

    @Test
    fun directionMatchesNearestEdgeOfTomTomGeometry() {
        val segment = TomTomTraffic.parseSegment(JSONObject("""
            {
              "currentSpeed": 41, "freeFlowSpeed": 70, "openlr": "example",
              "coordinates": {"coordinate": [
                {"latitude": 43.0, "longitude": -80.0},
                {"latitude": 43.0, "longitude": -79.99},
                {"latitude": 43.01, "longitude": -79.99}
              ]}
            }
        """.trimIndent()))
        val point = TrafficPoint(43.0, -79.995)
        assertEquals("example", segment.openLr)
        assertEquals("EB", matchTrafficSegment(segment.points, point, 90f)?.direction)
        assertEquals("WB", matchTrafficSegment(segment.points.reversed(), point, 270f)?.direction)
        val northPoint = TrafficPoint(43.005, -79.99)
        assertEquals("NB", matchTrafficSegment(segment.points, northPoint, 0f)?.direction)
        assertEquals("SB", matchTrafficSegment(segment.points.reversed(), northPoint, 180f)?.direction)
        assertNull(matchTrafficSegment(segment.points, point, 270f)?.direction)
        assertNull(matchTrafficSegment(segment.points, point, null)?.direction)
        assertNull(matchTrafficSegment(segment.points, TrafficPoint(42.99, -79.995), 90f)?.direction)
    }

    @Test
    fun incompleteOrDegenerateGeometryCannotProduceDirection() {
        val segment = TomTomTraffic.parseSegment(JSONObject("""
            {
              "currentSpeed": 41, "freeFlowSpeed": 70,
              "coordinates": {"coordinate": [
                {"latitude": 43.0, "longitude": -80.0}, {},
                {"latitude": 43.0, "longitude": -79.99}
              ]}
            }
        """.trimIndent()))
        val point = TrafficPoint(43.0, -80.0)
        assertNull(matchTrafficSegment(segment.points, point, 90f))
        assertNull(matchTrafficSegment(listOf(point, point), point, 90f))
    }

    private fun sample(at: Long, speed: String) =
        DriveBuddyShadowClient.TelemetrySnapshot(at, mapOf("vEgo" to speed))
}
