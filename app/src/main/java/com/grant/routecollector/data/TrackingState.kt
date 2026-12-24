package com.grant.routecollector.data

import kotlinx.coroutines.flow.MutableStateFlow

data class RecentZone(
    val markerId: Long,
    val kind: String,
    val label: String,
    val pairId: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

data class DriverAlert(
    val text: String,
    val kind: String = "info",
    val markerId: Long? = null,
    val timestamp: Long = System.currentTimeMillis()
)

object TrackingState {
    val activeDriveId = MutableStateFlow<Long?>(null)
    val latestLat = MutableStateFlow<Double?>(null)
    val latestLon = MutableStateFlow<Double?>(null)
    val latestSpeedKph = MutableStateFlow<Float?>(null)
    val latestBearingDegrees = MutableStateFlow<Float?>(null)
    val currentPostedSpeed = MutableStateFlow<Int?>(null)
    val currentSpeedIsCollected = MutableStateFlow(false)
    // Mapped values are advisory only; the existing receiver still requires a collected capture.
    val currentSpeedIsMapped = MutableStateFlow(false)
    data class RoadIdentity(val wayId: Long, val latitude: Double, val longitude: Double)
    @Volatile var roadIdentity: RoadIdentity? = null
    fun roadIdentityNote(latitude: Double, longitude: Double): String {
        val identity = roadIdentity ?: return ""
        val distance = FloatArray(1)
        android.location.Location.distanceBetween(latitude, longitude, identity.latitude, identity.longitude, distance)
        return if (distance[0] <= 20f) "; roadWay=${identity.wayId}" else ""
    }
    val activeZoneKinds = MutableStateFlow<Set<String>>(emptySet())
    val activeRoadAlerts = MutableStateFlow<Set<String>>(emptySet())
    val overSpeedActive = MutableStateFlow(false)
    val walkingAutoStopSeconds = MutableStateFlow<Int?>(null)
    val driverAlert = MutableStateFlow<DriverAlert?>(null)
    val recentZones = MutableStateFlow<List<RecentZone>>(emptyList())
    val hardBrakeActive = MutableStateFlow(false)
    val hardBrakeG = MutableStateFlow(0f)
    val hardBrakeCount = MutableStateFlow(0)
    val completedDriveId = MutableStateFlow<Long?>(null)
    // Debug shadow-test transport only. Never tied to cruise/CAN control.
    val shadowSettingsRevision = MutableStateFlow(0)
    val shadowStatus = MutableStateFlow("Off")
    // Null = unknown/unavailable/disconnected. Never treat null as a safe empty lane.
    val shadowLeftBlindspot = MutableStateFlow<Boolean?>(null)
    val shadowRightBlindspot = MutableStateFlow<Boolean?>(null)
    val shadowBlindspotStatus = MutableStateFlow("Not connected")

    fun rememberZone(markerId: Long, kind: String, label: String, note: String) {
        val pair = Regex("pair=([A-Za-z0-9-]+)").find(note)?.groupValues?.getOrNull(1)
        val item = RecentZone(markerId = markerId, kind = kind, label = label, pairId = pair)
        recentZones.value = (listOf(item) + recentZones.value.filterNot { it.markerId == markerId }).take(3)
    }

    fun dismissRecentZone(markerId: Long) {
        recentZones.value = recentZones.value.filterNot { it.markerId == markerId }
    }

    fun postDriverAlert(text: String, kind: String = "info", markerId: Long? = null) {
        driverAlert.value = DriverAlert(text = text, kind = kind, markerId = markerId)
    }
}

