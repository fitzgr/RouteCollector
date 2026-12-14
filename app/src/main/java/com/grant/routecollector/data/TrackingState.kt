package com.grant.routecollector.data

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.grant.routecollector.integration.LiveSpeed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal fun recentZoneSeconds(remainingMs: Long): Int =
    ((remainingMs.coerceAtLeast(0L) + 999L) / 1_000L).toInt()

data class RecentZone(
    val markerId: Long,
    val kind: String,
    val label: String,
    val pairId: String? = null,
    val keepUntilElapsed: Long
)

data class DriverAlert(
    val text: String,
    val kind: String = "info",
    val markerId: Long? = null,
    val timestamp: Long = System.currentTimeMillis()
)

object TrackingState {
    internal const val RECENT_ZONE_KEEP_MS = 8_000L
    private val recentZoneHandler by lazy { Handler(Looper.getMainLooper()) }
    private val keepExpiredZones = Runnable {
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (recentZones.value.firstOrNull()?.keepUntilElapsed?.let { it <= now } == true) {
                keepAllRecentZones()
            }
        }
    }
    val activeDriveId = MutableStateFlow<Long?>(null)
    val latestLat = MutableStateFlow<Double?>(null)
    val latestLon = MutableStateFlow<Double?>(null)
    val latestSpeedKph = MutableStateFlow<Float?>(null)
    val gpsSpeedDiagnostic = MutableStateFlow<Pair<Float, Long>?>(null)
    internal val liveSpeed = MutableStateFlow<LiveSpeed?>(null)
    val latestBearingDegrees = MutableStateFlow<Float?>(null)
    val currentPostedSpeed = MutableStateFlow<Int?>(null)
    val currentSpeedIsCollected = MutableStateFlow(false)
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
    val tomTomStatus = MutableStateFlow("Off")
    val tomTomFlow = MutableStateFlow<com.grant.routecollector.integration.TomTomTraffic.Flow?>(null)
    val shadowStatus = MutableStateFlow("Off")
    // Null = unknown/unavailable/disconnected. Never treat null as a safe empty lane.
    val shadowLeftBlindspot = MutableStateFlow<Boolean?>(null)
    val shadowRightBlindspot = MutableStateFlow<Boolean?>(null)
    val shadowBlindspotStatus = MutableStateFlow("Not connected")

    @Synchronized
    fun rememberZone(markerId: Long, kind: String, label: String, note: String) {
        val pair = Regex("pair=([A-Za-z0-9-]+)").find(note)?.groupValues?.getOrNull(1)
        val now = SystemClock.elapsedRealtime()
        val deadline = now + RECENT_ZONE_KEEP_MS
        val item = RecentZone(markerId, kind, label, pair, deadline)
        recentZones.update { zones ->
            (listOf(item) + zones.filterNot { it.markerId == markerId || it.keepUntilElapsed <= now }
                .map { it.copy(keepUntilElapsed = deadline) })
        }
        recentZoneHandler.removeCallbacks(keepExpiredZones)
        recentZoneHandler.postDelayed(keepExpiredZones, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    @Synchronized
    fun keepAllRecentZones() {
        val ids = recentZones.value.map { it.markerId }.toSet()
        recentZones.value = emptyList()
        driverAlert.update { alert ->
            if (alert?.kind == "red_light_camera_remove_available" && alert.markerId in ids) null else alert
        }
    }

    @Synchronized
    fun dismissRecentZone(markerId: Long) {
        recentZones.update { zones -> zones.filterNot { it.markerId == markerId } }
        driverAlert.update { alert ->
            if (alert?.kind == "red_light_camera_remove_available" && alert.markerId == markerId) null else alert
        }
    }

    @Synchronized
    fun dismissRecentPair(pairId: String) {
        recentZones.update { zones -> zones.filterNot { it.pairId == pairId } }
    }

    fun postDriverAlert(text: String, kind: String = "info", markerId: Long? = null) {
        driverAlert.value = DriverAlert(text = text, kind = kind, markerId = markerId)
    }
}
