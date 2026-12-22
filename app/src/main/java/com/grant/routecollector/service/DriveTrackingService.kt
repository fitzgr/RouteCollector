package com.grant.routecollector.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.media.AudioManager
import android.media.ToneGenerator
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.*
import com.grant.routecollector.MainActivity
import com.grant.routecollector.BuildConfig
import com.grant.routecollector.integration.DriveBuddyShadowClient
import com.grant.routecollector.integration.LiveSpeedSelector
import com.grant.routecollector.integration.TomTomTraffic
import com.grant.routecollector.integration.TrafficApiDiagnostics
import com.grant.routecollector.integration.TrafficApiEndpoint
import com.grant.routecollector.integration.TrafficPoint
import com.grant.routecollector.integration.matchTrafficSegment
import com.grant.routecollector.data.*
import com.grant.routecollector.map.RoadSpeedResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import java.io.IOException
import com.grant.routecollector.integration.ReceiverBackoff
import java.util.Locale
import kotlin.math.abs

class DriveTrackingService : Service(), TextToSpeech.OnInitListener, SensorEventListener {
    private data class ShadowSnapshot(val driveId: Long?, val speed: Int?, val collected: Boolean, val revision: Int)
    companion object {
        const val ACTION_START = "routecollector.START"
        const val ACTION_STOP = "routecollector.STOP"
        const val ACTION_CLEAR_SPEED_ZONE = "routecollector.CLEAR_SPEED_ZONE"
        const val ACTION_SPEAK = "routecollector.SPEAK"
        const val EXTRA_SPEAK_TEXT = "speakText"
        const val EXTRA_DRIVE_ID = "driveId"
        private const val CHANNEL_ID = "drive_tracking"
        private const val NOTIFICATION_ID = 101
        private const val ACTIVE_ZONE_RADIUS_METRES = 70f
        private const val REDUCTION_WARNING_RADIUS_METRES = 300f
        private const val PREFS = "routecollector_overlay"
        private const val PREF_CAMERA_WARNING_METRES = "red_light_camera_warning_metres"
        private const val PREF_SPEED_TOLERANCE_PREFIX = "speed_tolerance_"
        private const val NO_DRIVING_SPEED_KPH = 5f
        private const val DRIVING_CONFIRMED_SPEED_KPH = 15f
        private const val AUTO_END_NO_MOVEMENT_MILLIS = 10 * 60 * 1000L
        private const val AUTO_END_MOVEMENT_METRES = 25f
        private const val AUTO_END_MAX_ACCURACY_METRES = 25f
        private const val SAME_DIRECTION_TOLERANCE_DEGREES = 50f
        private const val REVERSE_DIRECTION_MIN_DEGREES = 120f
        private const val OSM_SPEED_RETRY_MILLIS = 30_000L
        private const val OSM_SPEED_MOVING_REFRESH_MILLIS = 30_000L
        private const val SPEED_RECOVERY_HYSTERESIS_KPH = 2f
        private const val OVERSPEED_CONFIRM_MILLIS = 3_000L
        private const val ZONE_TURN_EXIT_DEGREES = 65f
        private const val DEER_PAIR_MAX_METRES = 2_000f
        private const val PEDESTRIAN_MIN_WARNING_METRES = 120f
        private const val PEDESTRIAN_MAX_WARNING_METRES = 350f
        private const val PREF_HARD_BRAKE_G = "hard_brake_threshold_g"
        private const val DEFAULT_HARD_BRAKE_G = 0.30f
        private const val HARD_BRAKE_COOLDOWN_MILLIS = 4_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var client: FusedLocationProviderClient
    private lateinit var audioManager: AudioManager
    private lateinit var sensorManager: SensorManager
    private val warningTone = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
    private val recoveryTone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dao by lazy { AppDatabase.get(this).dao() }
    private var driveId: Long? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val warnedReductionMarkerIds = mutableSetOf<Long>()
    private val announcedMarkerIds = mutableSetOf<Long>()
    private val warnedCameraMarkerIds = mutableSetOf<Long>()
    private val verifiedCameraMarkerIds = mutableSetOf<Long>()
    private val camerasCurrentlyInRange = mutableSetOf<Long>()
    private val passiveReverseMarkerIds = mutableSetOf<Long>()
    private val previousMarkerDistances = mutableMapOf<Long, Float>()
    private val markerBearingCache = mutableMapOf<Long, Float?>()
    private var currentSpeedLimit: Int? = null
    private var overSpeedAlertActive = false
    private var overSpeedSinceElapsedRealtime: Long? = null
    private val activeDeerPairIds = mutableSetOf<String>()
    private var noMovementSinceElapsedRealtime: Long? = null
    private var noMovementAnchor: Location? = null
    private var drivingWasConfirmed = false
    private var previousLocationForBearing: Location? = null
    private var currentTravelBearing: Float? = null
    private var lastOsmSpeedAttemptElapsedRealtime = 0L
    private var osmSpeedLookupInFlight = false
    private var speedZoneManuallyCleared = false
    private var lastSpeedRoadBearing: Float? = null
    private var resolvedRoadName: String? = null
    private var collectedSpeedRoadName: String? = null
    private val activeZoneEntryBearings = mutableMapOf<String, Float>()
    private var musicPausedForPrompt = false
    private val pendingSpeech = mutableListOf<String>()
    private var speechInProgress = 0
    private var latestLinearAcceleration = 0f
    private var previousSpeedMps: Float? = null
    private var previousSpeedTimeMillis: Long? = null
    private var latestGpsDecelG = 0f
    private var lastHardBrakeElapsedRealtime = 0L
    private var liveSpeedSelector = LiveSpeedSelector(0L)

    private fun publishLiveSpeed() {
        if (driveId == null) return
        TrackingState.liveSpeed.value = liveSpeedSelector.select(
            SystemClock.elapsedRealtime(), TrackingState.latestSpeedKph.value
        )
    }

    private fun startLiveSpeedDisplay() {
        scope.launch(Dispatchers.Main.immediate) {
            TrackingState.activeDriveId.collectLatest { id ->
                if (id == null) return@collectLatest
                coroutineScope {
                    launch {
                        while (isActive) {
                            publishLiveSpeed()
                            delay(100L)
                        }
                    }
                    if (BuildConfig.DEBUG) pollCarSpeed()
                }
            }
        }
    }

    private suspend fun pollCarSpeed() {
        TrackingState.shadowSettingsRevision.collectLatest {
            val prefs = getSharedPreferences("drivebuddy_shadow", MODE_PRIVATE)
            val endpoint = prefs.getString("endpoint", "").orEmpty().trim()
            val token = prefs.getString("token", "").orEmpty()
            liveSpeedSelector.observe(null, System.currentTimeMillis(), SystemClock.elapsedRealtime())
            if (!endpoint.endsWith("/v1/advisory") ||
                !(endpoint.startsWith("http://") || endpoint.startsWith("https://")) || token.length < 16
            ) return@collectLatest
            val client = DriveBuddyShadowClient(endpoint, token)
            val backoff = ReceiverBackoff(500L)
            while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                val snapshot = withContext(Dispatchers.IO) { runCatching { client.readTelemetry() }.getOrNull() }
                liveSpeedSelector.observe(snapshot, System.currentTimeMillis(), SystemClock.elapsedRealtime())
                publishLiveSpeed()
                delay(backoff.nextDelay(snapshot != null))
            }
        }
    }

    private val traffic = com.grant.routecollector.integration.TrafficMonitor(this, scope) { message ->
        if (!ttsReady || speechInProgress != 0) false else {
            speak(message)
            true
        }
    }
    private val hereMonitor by lazy { com.grant.routecollector.integration.HereTrafficMonitor(this, scope) }
    private var lastTomTomRequest: Long? = null
    private var tomTomRequest: Job? = null

    private fun pollTomTom(location: Location) {
        val id = driveId ?: return
        val key = TomTomTraffic.key(this)
        if (!TomTomTraffic.enabled(this) || key.isBlank()) {
            tomTomRequest?.cancel()
            TrackingState.tomTomStatus.value = "Off"
            TrackingState.tomTomFlow.value = null
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (tomTomRequest?.isActive == true || lastTomTomRequest?.let { now - it < 60_000L } == true) return
        lastTomTomRequest = now
        val point = TrafficPoint(location.latitude, location.longitude)
        val heading = currentTravelBearing.takeIf { location.hasSpeed() && location.speed * 3.6f > NO_DRIVING_SPEED_KPH }
        val road = resolvedRoadName
        tomTomRequest = scope.launch(Dispatchers.Main.immediate) {
            val report = StringBuilder().apply {
                appendLine(java.time.Instant.now())
                road?.let { appendLine("Local road: $it") }
                heading?.let { appendLine("Vehicle heading: %.1f°".format(Locale.CANADA, it)) }
            }
            val ticket = TrafficApiDiagnostics.begin(TrafficApiEndpoint.TOM_FLOW)
            try {
                TrackingState.tomTomStatus.value = "Checking traffic"
                val segment = withContext(Dispatchers.IO) { TomTomTraffic.fetch(key, point.lat, point.lon) }
                val match = matchTrafficSegment(segment.points, point, heading)
                val flow = segment.flow.copy(direction = match?.direction)
                TrackingState.tomTomFlow.value = flow
                traffic.updateFlow(segment)
                TrackingState.tomTomStatus.value = "Live traffic received"
                TrafficApiDiagnostics.finish(ticket, "OK ${flow.currentKph} km/h",
                    "HTTP 200; current ${flow.currentKph} km/h, free flow ${flow.freeFlowKph} km/h; " +
                        "closed: ${flow.closed}; direction: ${flow.direction ?: "unverified"}")
                report.appendLine("Traffic: ${flow.currentKph} km/h, free flow: ${flow.freeFlowKph} km/h")
                report.appendLine("Road class: ${flow.roadClass}, confidence: ${flow.confidence}, closed: ${flow.closed}")
                segment.openLr?.let { report.appendLine("Segment OpenLR: $it") }
                report.appendLine("Segment vertices: ${segment.points.size}")
                match?.let {
                    report.appendLine("Segment bearing: %.1f°, distance: %.1f m".format(Locale.CANADA, it.segmentBearing, it.distanceMetres))
                    it.headingDifference?.let { difference ->
                        report.appendLine("Heading difference: %.1f°".format(Locale.CANADA, difference))
                    }
                }
                report.append("Direction match: ${flow.direction ?: "unavailable"}")
            } catch (e: CancellationException) {
                TrafficApiDiagnostics.finish(ticket, "Cancelled", "Check cancelled")
                throw e
            } catch (e: Exception) {
                TrackingState.tomTomFlow.value = null
                traffic.updateFlow(null)
                val reason = e.message?.takeIf { it.matches(Regex("TomTom HTTP [0-9]{3}")) } ?: e.javaClass.simpleName
                TrackingState.tomTomStatus.value = "Unavailable: $reason"
                TrafficApiDiagnostics.finish(ticket, if (reason.startsWith("TomTom HTTP ")) reason.removePrefix("TomTom ") else "Failed", reason)
                report.append("Traffic request failed: $reason")
                Log.w("DriveBuddyTomTom", "Traffic request failed: ${e.javaClass.simpleName}")
            }
            TomTomTraffic.record(this@DriveTrackingService, id, report.toString())
        }
    }

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val id = driveId ?: return
            for (location in result.locations) {
                TrackingState.latestLat.value = location.latitude; TrackingState.latestLon.value = location.longitude
                val actualSpeedKph = if (location.hasSpeed()) location.speed * 3.6f else null
                TrackingState.gpsSpeedDiagnostic.value = actualSpeedKph?.takeIf { it.isFinite() && it >= 0f }?.let { it to (location.elapsedRealtimeNanos / 1_000_000L) }
                updateBrakingFromGps(location)
                TrackingState.latestSpeedKph.value = actualSpeedKph; updateTravelBearing(location, actualSpeedKph); clearSafetyZonesAfterTurn(); clearCollectedSpeedAfterTurn(location); bootstrapPostedSpeedFromOsm(location); checkOverSpeedThreshold(actualSpeedKph); if (checkNoMovementAutoEnd(location, actualSpeedKph)) return
                publishLiveSpeed()
                pollTomTom(location)
                hereMonitor.poll(location, currentTravelBearing, resolvedRoadName)
                traffic.poll(location, hereMonitor.currentReports(),
                    com.grant.routecollector.integration.HereTraffic.config(this@DriveTrackingService).voice)
                scope.launch { dao.insertPoint(TrackPointEntity(driveId = id, timestamp = location.time, latitude = location.latitude, longitude = location.longitude, accuracyMetres = location.accuracy, speedMps = if (location.hasSpeed()) location.speed else null)); announceNearbyRoadFacts(location) }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        client = LocationServices.getFusedLocationProviderClient(this)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        tts = TextToSpeech(this, this)
        createChannel()
        startLiveSpeedDisplay()
        if (BuildConfig.DEBUG) {
            startShadowAdvisoryTransport()
            startBlindspotTelemetryReadOnly()
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_LINEAR_ACCELERATION || driveId == null) return
        val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
        latestLinearAcceleration = kotlin.math.sqrt(x * x + y * y + z * z)
        evaluateHardBrake()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun updateBrakingFromGps(location: Location) {
        if (!location.hasSpeed()) return
        val now = location.time.takeIf { it > 0L } ?: System.currentTimeMillis()
        val priorSpeed = previousSpeedMps
        val priorTime = previousSpeedTimeMillis
        latestGpsDecelG = if (priorSpeed != null && priorTime != null && now > priorTime) {
            val seconds = (now - priorTime) / 1000f
            ((priorSpeed - location.speed) / seconds / 9.80665f).coerceAtLeast(0f)
        } else 0f
        previousSpeedMps = location.speed
        previousSpeedTimeMillis = now
        evaluateHardBrake()
    }

    private fun evaluateHardBrake() {
        val id = driveId ?: return
        val speedKph = TrackingState.latestSpeedKph.value ?: return
        if (speedKph < 10f) return
        val threshold = getSharedPreferences(PREFS, MODE_PRIVATE).getFloat(PREF_HARD_BRAKE_G, DEFAULT_HARD_BRAKE_G)
        val sensorG = latestLinearAcceleration / 9.80665f
        val qualifies = (latestGpsDecelG >= threshold && sensorG >= threshold * 0.55f) ||
            latestGpsDecelG >= threshold * 1.20f
        if (!qualifies) return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - lastHardBrakeElapsedRealtime < HARD_BRAKE_COOLDOWN_MILLIS) return
        val lat = TrackingState.latestLat.value ?: return
        val lon = TrackingState.latestLon.value ?: return
        lastHardBrakeElapsedRealtime = nowElapsed
        val measuredG = maxOf(latestGpsDecelG, sensorG)
        TrackingState.hardBrakeG.value = measuredG
        TrackingState.hardBrakeActive.value = true
        TrackingState.hardBrakeCount.value += 1
        TrackingState.postDriverAlert("Hard braking " + "%.2f".format(Locale.CANADA, measuredG) + " g", kind = "hard_brake")
        mainHandler.postDelayed({ TrackingState.hardBrakeActive.value = false }, 1_800L)
        scope.launch {
            val note = "Hard brake; g=" + "%.3f".format(Locale.CANADA, measuredG) +
                "; gpsG=" + "%.3f".format(Locale.CANADA, latestGpsDecelG) +
                "; sensorG=" + "%.3f".format(Locale.CANADA, sensorG) +
                "; thresholdG=" + "%.3f".format(Locale.CANADA, threshold) +
                "; speedKph=" + "%.1f".format(Locale.CANADA, speedKph)
            dao.insertMarker(MarkerEntity(id = 0, driveId = id, timestamp = System.currentTimeMillis(), latitude = lat, longitude = lon, kind = "hard_brake", note = note))
        }
    }
    override fun onInit(status: Int) { if (status == TextToSpeech.SUCCESS) { tts?.language = Locale.CANADA; tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() { override fun onStart(utteranceId: String?) = Unit; override fun onError(utteranceId: String?) { resumeMusicAfterPrompt() }; override fun onDone(utteranceId: String?) { resumeMusicAfterPrompt() } }); ttsReady = true; val queued = pendingSpeech.toList(); pendingSpeech.clear(); queued.forEach { speak(it) } } }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val requestedId = intent.getLongExtra(EXTRA_DRIVE_ID, -1L).takeIf { it > 0 }
                if (requestedId != null && requestedId == driveId) return START_NOT_STICKY
                driveId = requestedId
                driveId?.let {
                    tomTomRequest?.cancel()
                    traffic.reset(); hereMonitor.reset()
                    TrafficApiDiagnostics.startDrive()
                    lastTomTomRequest = null
                    if (TomTomTraffic.startDrive(this, it)) {
                        TrackingState.tomTomFlow.value = null
                        TrackingState.tomTomStatus.value = if (TomTomTraffic.enabled(this)) "Waiting for location" else "Off"
                    }
                    liveSpeedSelector = LiveSpeedSelector(SystemClock.elapsedRealtime())
                    TrackingState.liveSpeed.value = null
                    warnedReductionMarkerIds.clear(); announcedMarkerIds.clear(); warnedCameraMarkerIds.clear(); verifiedCameraMarkerIds.clear(); camerasCurrentlyInRange.clear(); passiveReverseMarkerIds.clear(); previousMarkerDistances.clear(); markerBearingCache.clear()
                    previousLocationForBearing = null; currentTravelBearing = null; currentSpeedLimit = null; previousSpeedMps = null; previousSpeedTimeMillis = null; latestGpsDecelG = 0f; lastHardBrakeElapsedRealtime = 0L; overSpeedAlertActive = false; overSpeedSinceElapsedRealtime = null; activeDeerPairIds.clear(); noMovementSinceElapsedRealtime = null; noMovementAnchor = null; drivingWasConfirmed = false; lastOsmSpeedAttemptElapsedRealtime = 0L; osmSpeedLookupInFlight = false; speedZoneManuallyCleared = false; lastSpeedRoadBearing = null; resolvedRoadName = null; collectedSpeedRoadName = null
                    TrackingState.recentZones.value = emptyList(); TrackingState.walkingAutoStopSeconds.value = null; TrackingState.hardBrakeActive.value = false; TrackingState.hardBrakeG.value = 0f; TrackingState.hardBrakeCount.value = 0; TrackingState.completedDriveId.value = null; TrackingState.currentPostedSpeed.value = null; TrackingState.currentSpeedIsCollected.value = false; TrackingState.latestSpeedKph.value = null; TrackingState.gpsSpeedDiagnostic.value = null; TrackingState.latestBearingDegrees.value = null; TrackingState.activeZoneKinds.value = emptySet(); TrackingState.currentSpeedIsCollected.value = false; TrackingState.activeDriveId.value = it
                    startForeground(NOTIFICATION_ID, buildNotification()); beginUpdates()
                }
            }
            ACTION_CLEAR_SPEED_ZONE -> clearSpeedZone()
            ACTION_SPEAK -> intent.getStringExtra(EXTRA_SPEAK_TEXT)?.takeIf { it.isNotBlank() }?.let { speak(it) }
            ACTION_STOP -> stopTracking()
        }
        return START_NOT_STICKY
    }

    /**
     * Optional development test only. Observes existing posted-speed state; never
     * changes cruise control, openpilot, CAN frames, braking or steering.
     * Does not run at all in release builds, or send unless explicitly enabled.
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun startShadowAdvisoryTransport() {
        scope.launch {
            combine(
                TrackingState.activeDriveId,
                TrackingState.currentPostedSpeed,
                TrackingState.currentSpeedIsCollected,
                TrackingState.shadowSettingsRevision
            ) { id, speed, collected, revision ->
                ShadowSnapshot(id, speed, collected, revision)
            }.debounce(300L).distinctUntilChanged().collectLatest { snapshot ->
                val prefs = getSharedPreferences("drivebuddy_shadow", MODE_PRIVATE)
                if (!prefs.getBoolean("enabled", false)) {
                    TrackingState.shadowStatus.value = "Off"
                    return@collectLatest
                }
                if (snapshot.driveId == null || snapshot.speed == null || !snapshot.collected) {
                    TrackingState.shadowStatus.value = "On: waiting for a captured speed-zone marker"
                    return@collectLatest
                }
                val endpoint = prefs.getString("endpoint", "")?.trim().orEmpty()
                val token = prefs.getString("token", "").orEmpty()
                if (!(endpoint.startsWith("http://") || endpoint.startsWith("https://")) ||
                    token.length < 16 || snapshot.speed !in 20..130) {
                    TrackingState.shadowStatus.value = "Invalid receiver settings or speed"
                    return@collectLatest
                }
                val backoff = ReceiverBackoff(500L)
                while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    val delivered = try {
                        DriveBuddyShadowClient(endpoint, token).send(
                            postedSpeedKph = snapshot.speed,
                            collected = snapshot.collected,
                            driveId = snapshot.driveId,
                        )
                    } catch (e: IOException) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        TrackingState.shadowStatus.value = "Shadow receiver unavailable: ${e.javaClass.simpleName}. Retrying…"
                        delay(backoff.nextDelay(false))
                        continue
                    } catch (e: org.json.JSONException) {
                        false
                    }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    TrackingState.shadowStatus.value = if (delivered) {
                        "Delivered posted ${snapshot.speed} → suggested ${snapshot.speed + DriveBuddyShadowClient.SPEED_OFFSET_KPH} km/h (shadow only)"
                    } else {
                        "Shadow receiver rejected advisory"
                    }
                    break
                }
            }
        }
    }

    /**
     * Read-only Comma -> Android blind-spot telemetry. Independently enabled from
     * the Android -> Comma speed advisory sender. There are NO vehicle commands.
     * The phone only knows the Comma's last validated telemetry; missing data
     * must never be interpreted as a clear blind spot.
     */
    private fun startBlindspotTelemetryReadOnly() {
        scope.launch {
            TrackingState.shadowSettingsRevision.collectLatest {
                val prefs = getSharedPreferences("drivebuddy_shadow", MODE_PRIVATE)
                val enabled = prefs.getBoolean("blindspot_enabled", false)
                val endpoint = prefs.getString("endpoint", "")?.trim().orEmpty()
                val token = prefs.getString("token", "").orEmpty()
                val configured = endpoint.endsWith("/v1/advisory") &&
                    (endpoint.startsWith("http://") || endpoint.startsWith("https://")) &&
                    token.length >= 16

                if (!enabled || !configured) {
                    TrackingState.shadowLeftBlindspot.value = null
                    TrackingState.shadowRightBlindspot.value = null
                    TrackingState.shadowBlindspotStatus.value =
                        if (enabled) "Signal unavailable — receiver not configured" else "Off"
                    return@collectLatest
                }
                val client = DriveBuddyShadowClient(endpoint, token)
                val backoff = ReceiverBackoff(500L)
                while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    val snapshot = runCatching { client.readBlindspots() }.getOrNull()
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    TrackingState.shadowLeftBlindspot.value = snapshot?.leftOccupied
                    TrackingState.shadowRightBlindspot.value = snapshot?.rightOccupied
                    TrackingState.shadowBlindspotStatus.value =
                        if (snapshot == null) "Signal unavailable — Comma data missing or stale"
                        else "Receiving Comma blind-spot telemetry"
                    delay(backoff.nextDelay(snapshot != null))
                }
            }
        }
    }

    private fun beginUpdates() { if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) { stopSelf(); return }; val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2_000L).setMinUpdateDistanceMeters(5f).setMinUpdateIntervalMillis(1_000L).build(); client.requestLocationUpdates(request, callback, mainLooper) }
    private fun updateTravelBearing(location: Location, actualSpeedKph: Float?) { if (actualSpeedKph != null && actualSpeedKph > NO_DRIVING_SPEED_KPH) { currentTravelBearing = when { location.hasBearing() -> normalizeBearing(location.bearing); previousLocationForBearing != null -> normalizeBearing(previousLocationForBearing!!.bearingTo(location)); else -> currentTravelBearing }; TrackingState.latestBearingDegrees.value = currentTravelBearing }; previousLocationForBearing = Location(location) }
    private fun bootstrapPostedSpeedFromOsm(location: Location) {
        val moving = location.hasSpeed() && location.speed > 0f
        if (osmSpeedLookupInFlight || speedZoneManuallyCleared) return
        if (currentSpeedLimit != null && !moving) return
        val now = SystemClock.elapsedRealtime()
        val refreshMillis = if (moving) OSM_SPEED_MOVING_REFRESH_MILLIS else OSM_SPEED_RETRY_MILLIS
        if (lastOsmSpeedAttemptElapsedRealtime != 0L && now - lastOsmSpeedAttemptElapsedRealtime < refreshMillis) return
        lastOsmSpeedAttemptElapsedRealtime = now
        osmSpeedLookupInFlight = true
        val latitude = location.latitude
        val longitude = location.longitude
        scope.launch {
            try {
                val result = RoadSpeedResolver.findPostedSpeed(latitude, longitude)
                if (result == null) mainHandler.post { traffic.clearRoad() }
                if (result != null && driveId != null && !speedZoneManuallyCleared) {
                    mainHandler.post {
                        if (result.trafficRoadUnambiguous) {
                            traffic.road(location, result.roadName, result.roadRef, result.distanceMetres)
                        } else traffic.clearRoad()
                    }
                    val previousRoad = resolvedRoadName
                    resolvedRoadName = result.roadName ?: previousRoad
                    val collected = TrackingState.currentSpeedIsCollected.value
                    val roadChanged = collected && collectedSpeedRoadName != null && result.roadName != null &&
                        !collectedSpeedRoadName.equals(result.roadName, ignoreCase = true)
                    if (roadChanged) {
                        currentSpeedLimit = result.speedKph
                        TrackingState.currentSpeedIsCollected.value = false
                        TrackingState.currentPostedSpeed.value = result.speedKph
                        collectedSpeedRoadName = null
                        lastSpeedRoadBearing = currentTravelBearing
                        overSpeedAlertActive = false
                        TrackingState.postDriverAlert("Road changed • ${result.roadName ?: "new road"} • ${result.speedKph} km/h", kind = "road_speed_changed")
                    } else if (!collected || currentSpeedLimit == null) {
                        currentSpeedLimit = result.speedKph
                        TrackingState.currentSpeedIsCollected.value = false
                        TrackingState.currentPostedSpeed.value = result.speedKph
                        overSpeedAlertActive = false
                    }
                }
            } finally {
                osmSpeedLookupInFlight = false
            }
        }
    }
    private fun clearSpeedZone() {
        currentSpeedLimit = null
        TrackingState.currentSpeedIsCollected.value = false
        TrackingState.currentPostedSpeed.value = null
        overSpeedAlertActive = false
        speedZoneManuallyCleared = false
        lastSpeedRoadBearing = null
        collectedSpeedRoadName = null
        lastOsmSpeedAttemptElapsedRealtime = 0L
        TrackingState.postDriverAlert("Posted speed pending", kind = "speed_pending")
        val lat = TrackingState.latestLat.value
        val lon = TrackingState.latestLon.value
        if (lat != null && lon != null) bootstrapPostedSpeedFromOsm(Location("speed-refresh").apply { latitude = lat; longitude = lon })
    }

    private fun checkNoMovementAutoEnd(location: Location, actualSpeedKph: Float?): Boolean {
        if (actualSpeedKph != null && actualSpeedKph >= DRIVING_CONFIRMED_SPEED_KPH) drivingWasConfirmed = true
        if (!drivingWasConfirmed || !location.hasAccuracy() || location.accuracy > AUTO_END_MAX_ACCURACY_METRES) {
            noMovementSinceElapsedRealtime = null
            noMovementAnchor = null
            TrackingState.walkingAutoStopSeconds.value = null
            return false
        }

        // A positive GPS speed is direct evidence that the vehicle is moving. Do not show
        // the stationary countdown while speed is non-zero; continually move the anchor
        // forward so the 10-minute timer can only begin after the vehicle actually stops.
        if (actualSpeedKph != null && actualSpeedKph > 2f) {
            noMovementAnchor = Location(location)
            noMovementSinceElapsedRealtime = null
            TrackingState.walkingAutoStopSeconds.value = null
            return false
        }

        val anchor = noMovementAnchor
        if (anchor == null) {
            noMovementAnchor = Location(location)
            noMovementSinceElapsedRealtime = SystemClock.elapsedRealtime()
            TrackingState.walkingAutoStopSeconds.value = (AUTO_END_NO_MOVEMENT_MILLIS / 1000L).toInt()
            return false
        }

        if (anchor.distanceTo(location) >= AUTO_END_MOVEMENT_METRES) {
            noMovementAnchor = Location(location)
            noMovementSinceElapsedRealtime = null
            TrackingState.walkingAutoStopSeconds.value = null
            return false
        }

        val since = noMovementSinceElapsedRealtime ?: SystemClock.elapsedRealtime().also { noMovementSinceElapsedRealtime = it }
        val elapsed = SystemClock.elapsedRealtime() - since
        val remaining = ((AUTO_END_NO_MOVEMENT_MILLIS - elapsed).coerceAtLeast(0L) + 999L) / 1000L
        TrackingState.walkingAutoStopSeconds.value = remaining.toInt()
        if (elapsed < AUTO_END_NO_MOVEMENT_MILLIS) return false

        TrackingState.walkingAutoStopSeconds.value = null
        speak("Driving mode automatically stopped. Drive saved.")
        stopTracking()
        return true
    }

    private fun defaultTolerance(speed: Int): Int = if (speed >= 100) 9 else 8
    private fun getSpeedTolerance(speed: Int): Int = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("$PREF_SPEED_TOLERANCE_PREFIX$speed", defaultTolerance(speed))
    private fun checkOverSpeedThreshold(actualSpeedKph: Float?) {
        val posted = TrackingState.currentPostedSpeed.value ?: run {
            overSpeedAlertActive = false
            TrackingState.overSpeedActive.value = false
            return
        }
        // Keep speed warnings on the existing GPS input.
        val actual = actualSpeedKph ?: run {
            overSpeedAlertActive = false
            TrackingState.overSpeedActive.value = false
            return
        }
        val tolerance = getSpeedTolerance(posted)
        val threshold = posted + tolerance
        val displayedActual = actual.toInt()
        val shouldWarn = displayedActual > threshold
        val now = SystemClock.elapsedRealtime()
        if (!shouldWarn) overSpeedSinceElapsedRealtime = null
        else if (!overSpeedAlertActive && overSpeedSinceElapsedRealtime == null) overSpeedSinceElapsedRealtime = now
        val sustainedMillis = overSpeedSinceElapsedRealtime?.let { now - it } ?: 0L
        Log.d(
            "RouteCollectorSpeed",
            "posted=$posted tolerance=$tolerance threshold=$threshold actual=${"%.1f".format(Locale.US, actual)} displayed=$displayedActual warn=$shouldWarn sustainedMs=$sustainedMillis active=$overSpeedAlertActive"
        )
        if (!overSpeedAlertActive && shouldWarn && sustainedMillis >= OVERSPEED_CONFIRM_MILLIS) {
            overSpeedAlertActive = true
            overSpeedSinceElapsedRealtime = null
            TrackingState.overSpeedActive.value = true
            warningTone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 300)
            speak("Speed warning. $displayedActual in a $posted zone")
        } else if (overSpeedAlertActive && displayedActual <= threshold - SPEED_RECOVERY_HYSTERESIS_KPH) {
            overSpeedAlertActive = false
            overSpeedSinceElapsedRealtime = null
            TrackingState.overSpeedActive.value = false
            recoveryTone.startTone(ToneGenerator.TONE_PROP_ACK, 180)
            speak("Good")
        }
    }

    private suspend fun announceNearbyRoadFacts(location: Location) {
        val facts = dao.getSpokenRoadFacts()
        val configuredCameraMetres = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(PREF_CAMERA_WARNING_METRES, 200).toFloat()
        // Double the configured warning distance at 53 km/h; scale further at higher speeds.
        // When GPS speed is unavailable, retain the configured distance rather than guessing.
        val speedKph = if (location.hasSpeed()) (location.speed * 3.6f).coerceAtLeast(0f) else 0f
        val cameraWarningMetres = (configuredCameraMetres * maxOf(1f, 2f * speedKph / 53f)).coerceAtMost(1500f)
        val deerFacts = facts.filter { it.kind == "deer_zone_enter" }
        val observedCameraIds = mutableSetOf<Long>()
        for (fact in facts) {
            if (fact.kind == "red_light_camera" || fact.kind == "camera") observedCameraIds += fact.id
            val result = FloatArray(1); Location.distanceBetween(location.latitude, location.longitude, fact.latitude, fact.longitude, result); val distance = result[0]; val previousDistance = previousMarkerDistances[fact.id]; val approaching = previousDistance == null || distance < previousDistance; previousMarkerDistances[fact.id] = distance
            when (fact.kind) { "speed", "speed_advance" -> handleDirectionalSpeedFact(fact, distance, approaching); "red_light_camera", "camera" -> handleRedLightCamera(fact, distance, approaching, cameraWarningMetres); "deer_zone_enter" -> handleDeerZoneFact(fact, deerFacts, distance, approaching); "pedestrian_crossing" -> handlePedestrianCrossing(fact, distance, approaching); "passing_zone_start", "passing_zone_end" -> handlePassingZone(fact, distance, approaching); else -> handleZoneFact(fact, distance, approaching) }
        }
        camerasCurrentlyInRange.retainAll(observedCameraIds)
        TrackingState.activeRoadAlerts.value = if (camerasCurrentlyInRange.isNotEmpty()) TrackingState.activeRoadAlerts.value + "camera" else TrackingState.activeRoadAlerts.value - "camera"
    }

    private suspend fun handleDirectionalSpeedFact(fact: MarkerEntity, distance: Float, approaching: Boolean) {
        val targetSpeed = parseSpeed(fact.note) ?: return; val savedBearing = markerBearing(fact); val travelBearing = currentTravelBearing; val difference = if (savedBearing != null && travelBearing != null) bearingDifference(savedBearing, travelBearing) else null; val sameDirection = difference == null || difference <= SAME_DIRECTION_TOLERANCE_DEGREES; val reverseDirection = difference != null && difference >= REVERSE_DIRECTION_MIN_DEGREES
        if (reverseDirection) { if (approaching && distance <= ACTIVE_ZONE_RADIUS_METRES && fact.id !in passiveReverseMarkerIds) { passiveReverseMarkerIds += fact.id; val label = if (fact.kind == "speed_advance") "advance speed sign" else "speed zone marker"; TrackingState.postDriverAlert("Opposite-direction $label: $targetSpeed km/h — informational only", kind = "directional_speed_info", markerId = fact.id) }; return }
        if (!sameDirection) return
        if (fact.kind == "speed_advance") { if (approaching && distance <= ACTIVE_ZONE_RADIUS_METRES && fact.id !in announcedMarkerIds) { announcedMarkerIds += fact.id; speak("Reduce to $targetSpeed ahead") }; return }
        val current = currentSpeedLimit
        if (current != null && targetSpeed < current && fact.id !in warnedReductionMarkerIds && approaching && distance <= REDUCTION_WARNING_RADIUS_METRES && distance > ACTIVE_ZONE_RADIUS_METRES) { warnedReductionMarkerIds += fact.id; speak("Reduce to $targetSpeed") }
        if (fact.id !in announcedMarkerIds && approaching && distance <= ACTIVE_ZONE_RADIUS_METRES) { announcedMarkerIds += fact.id; currentSpeedLimit = targetSpeed; TrackingState.currentSpeedIsCollected.value = true; speedZoneManuallyCleared = false; lastSpeedRoadBearing = currentTravelBearing; collectedSpeedRoadName = resolvedRoadName; TrackingState.currentPostedSpeed.value = targetSpeed; overSpeedAlertActive = false; TrackingState.rememberZone(fact.id, "speed", "$targetSpeed km/h speed zone", fact.note); speak("$targetSpeed kilometre zone active") }
    }

    private fun handleDeerZoneFact(fact: MarkerEntity, deerFacts: List<MarkerEntity>, distance: Float, approaching: Boolean) {
        if (fact.id in announcedMarkerIds || !approaching || distance > ACTIVE_ZONE_RADIUS_METRES) return
        val savedBearing = parseCapturedBearing(fact.note) ?: return
        val pairToken = Regex("pair=([A-Za-z0-9-]+)").find(fact.note)?.groupValues?.getOrNull(1)
        val paired = if (pairToken != null) {
            deerFacts.any { other -> other.id != fact.id && Regex("pair=([A-Za-z0-9-]+)").find(other.note)?.groupValues?.getOrNull(1) == pairToken }
        } else {
            deerFacts.asSequence()
                .filter { it.id != fact.id && !it.note.contains("pair=") }
                .mapNotNull { other ->
                    val otherBearing = parseCapturedBearing(other.note) ?: return@mapNotNull null
                    val out = FloatArray(1)
                    Location.distanceBetween(fact.latitude, fact.longitude, other.latitude, other.longitude, out)
                    if (out[0] <= DEER_PAIR_MAX_METRES && bearingDifference(savedBearing, otherBearing) >= REVERSE_DIRECTION_MIN_DEGREES) out[0] else null
                }
                .minOrNull() != null
        }
        if (!paired) return
        val travel = currentTravelBearing ?: return; val difference = bearingDifference(savedBearing, travel)
        val phrase = when { difference <= SAME_DIRECTION_TOLERANCE_DEGREES -> if (isDeerHighRiskTime()) "Entering deer zone. Use high beams when safe." else "Entering deer zone"; difference >= REVERSE_DIRECTION_MIN_DEGREES -> "Deer zone ended"; else -> return }
        announcedMarkerIds += fact.id
        if (difference <= SAME_DIRECTION_TOLERANCE_DEGREES) {
            pairToken?.let { activeDeerPairIds += it }
            TrackingState.activeRoadAlerts.value = TrackingState.activeRoadAlerts.value + "deer"
            TrackingState.rememberZone(fact.id, "deer", "Deer crossing area", fact.note)
            speak(phrase)
        } else {
            pairToken?.let { activeDeerPairIds -= it }
            if (activeDeerPairIds.isEmpty()) {
                TrackingState.activeRoadAlerts.value = TrackingState.activeRoadAlerts.value - "deer"
                speak("Deer zone ended")
            }
        }
    }

    private fun clearCollectedSpeedAfterTurn(location: Location) {
        if (!TrackingState.currentSpeedIsCollected.value) return
        if (lastSpeedRoadBearing == null) { lastSpeedRoadBearing = currentTravelBearing; return }
        val entry = lastSpeedRoadBearing ?: return
        val travel = currentTravelBearing ?: return
        if (bearingDifference(entry, travel) < ZONE_TURN_EXIT_DEGREES) return
        currentSpeedLimit = null
        TrackingState.currentSpeedIsCollected.value = false
        TrackingState.currentPostedSpeed.value = null
        overSpeedAlertActive = false
        speedZoneManuallyCleared = false
        lastSpeedRoadBearing = null
        lastOsmSpeedAttemptElapsedRealtime = 0L
        TrackingState.postDriverAlert("Posted speed pending", kind = "speed_pending")
        bootstrapPostedSpeedFromOsm(location)
    }

    private fun handlePedestrianCrossing(fact: MarkerEntity, distance: Float, approaching: Boolean) {
        // A pedestrian crossing is one physical, bidirectional hazard. Do not compare
        // bearings here: the same saved marker must warn from either direction.
        val speed = TrackingState.latestSpeedKph.value ?: 50f
        val warning = (speed * 4f).coerceIn(PEDESTRIAN_MIN_WARNING_METRES, PEDESTRIAN_MAX_WARNING_METRES)
        val closeEnoughAfterGpsJump = distance <= ACTIVE_ZONE_RADIUS_METRES
        if ((approaching || closeEnoughAfterGpsJump) && distance <= warning) {
            TrackingState.activeRoadAlerts.value = TrackingState.activeRoadAlerts.value + "pedestrian"
            if (fact.id !in announcedMarkerIds) {
                announcedMarkerIds += fact.id
                speak("Pedestrian crossing ahead")
            }
        } else if (!approaching && distance > ACTIVE_ZONE_RADIUS_METRES) {
            TrackingState.activeRoadAlerts.value = TrackingState.activeRoadAlerts.value - "pedestrian"
        }
    }

    private suspend fun handlePassingZone(fact: MarkerEntity, distance: Float, approaching: Boolean) {
        // Passing-zone markers are direction-specific, but GPS course can wander on
        // bends and around the exact marker. Use a slightly wider capture radius and
        // heading tolerance than speed signs, while still rejecting opposing traffic.
        val passingRadiusMetres = 110f
        val passingDirectionToleranceDegrees = 70f
        if (fact.id in announcedMarkerIds || distance > passingRadiusMetres) return
        val saved = markerBearing(fact) ?: return
        val travel = currentTravelBearing ?: return
        val difference = bearingDifference(saved, travel)
        if (difference > passingDirectionToleranceDegrees) return
        // Do not require a monotonically decreasing distance once we are very close:
        // sparse/noisy GPS samples can jump across a saved marker between updates.
        if (!approaching && distance > ACTIVE_ZONE_RADIUS_METRES) return
        announcedMarkerIds += fact.id
        if (fact.kind == "passing_zone_start") {
            TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value + "passing"
            TrackingState.activeRoadAlerts.value = TrackingState.activeRoadAlerts.value + "passing"
            TrackingState.rememberZone(fact.id, "passing", "Oncoming traffic risk zone", fact.note)
            speak("Beware of oncoming traffic")
        } else {
            TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value - "passing"
            TrackingState.activeRoadAlerts.value = TrackingState.activeRoadAlerts.value - "passing"
            speak("Oncoming traffic risk cleared")
        }
    }

    private fun isDeerHighRiskTime(): Boolean {
        val lat = TrackingState.latestLat.value ?: return false
        val lon = TrackingState.latestLon.value ?: return false
        val cal = java.util.Calendar.getInstance()
        val day = cal.get(java.util.Calendar.DAY_OF_YEAR)
        val gamma = 2.0 * Math.PI / 365.0 * (day - 1)
        val eqTime = 229.18 * (0.000075 + 0.001868 * kotlin.math.cos(gamma) - 0.032077 * kotlin.math.sin(gamma) - 0.014615 * kotlin.math.cos(2 * gamma) - 0.040849 * kotlin.math.sin(2 * gamma))
        val decl = 0.006918 - 0.399912 * kotlin.math.cos(gamma) + 0.070257 * kotlin.math.sin(gamma) - 0.006758 * kotlin.math.cos(2 * gamma) + 0.000907 * kotlin.math.sin(2 * gamma) - 0.002697 * kotlin.math.cos(3 * gamma) + 0.00148 * kotlin.math.sin(3 * gamma)
        val latRad = Math.toRadians(lat)
        val zenith = Math.toRadians(90.833)
        val cosHa = ((kotlin.math.cos(zenith) / (kotlin.math.cos(latRad) * kotlin.math.cos(decl))) - kotlin.math.tan(latRad) * kotlin.math.tan(decl)).coerceIn(-1.0, 1.0)
        val haDeg = Math.toDegrees(kotlin.math.acos(cosHa))
        val tzMinutes = cal.timeZone.getOffset(cal.timeInMillis) / 60000.0
        val solarNoon = 720.0 - 4.0 * lon - eqTime + tzMinutes
        val sunrise = solarNoon - 4.0 * haDeg
        val sunset = solarNoon + 4.0 * haDeg
        val nowMinutes = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60.0 + cal.get(java.util.Calendar.MINUTE)
        return nowMinutes >= sunset - 30.0 || nowMinutes <= sunrise + 30.0
    }

    private suspend fun markerBearing(fact: MarkerEntity): Float? { parseCapturedBearing(fact.note)?.let { return it }; if (markerBearingCache.containsKey(fact.id)) return markerBearingCache[fact.id]; val points = fact.driveId?.let { dao.pointsBeforeMarker(it, fact.timestamp) }.orEmpty(); val bearing = if (points.size >= 2) { val newer = points[0]; val older = points[1]; val result = FloatArray(1); Location.distanceBetween(older.latitude, older.longitude, newer.latitude, newer.longitude, result); if (result[0] >= 3f) { val from = Location("marker-history").apply { latitude = older.latitude; longitude = older.longitude }; val to = Location("marker-history").apply { latitude = newer.latitude; longitude = newer.longitude }; normalizeBearing(from.bearingTo(to)) } else null } else null; markerBearingCache[fact.id] = bearing; return bearing }
    private fun parseCapturedBearing(note: String): Float? = Regex("bearing=(-?\\d+)").find(note)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.takeIf { it >= 0f }
    private fun normalizeBearing(value: Float): Float = ((value % 360f) + 360f) % 360f
    private fun bearingDifference(a: Float, b: Float): Float { val raw = abs(normalizeBearing(a) - normalizeBearing(b)); return if (raw > 180f) 360f - raw else raw }

    private fun clearSafetyZonesAfterTurn() {
        val travel = currentTravelBearing ?: return
        val active = TrackingState.activeZoneKinds.value
        if (active.isEmpty()) return
        val exited = active.filter { zone ->
            val entry = activeZoneEntryBearings[zone] ?: return@filter false
            bearingDifference(entry, travel) >= ZONE_TURN_EXIT_DEGREES
        }.toSet()
        if (exited.isNotEmpty()) {
            TrackingState.activeZoneKinds.value = active - exited
            val id = driveId
            val lat = TrackingState.latestLat.value
            val lon = TrackingState.latestLon.value
            if (id != null && lat != null && lon != null) {
                exited.forEach { zone ->
                    val kind = if (zone == "community") "community_safety_zone_end" else "senior_safety_zone_end"
                    val label = if (zone == "community") "Community safety zone end" else "Senior safety zone end"
                    scope.launch { dao.insertMarker(MarkerEntity(driveId = id, timestamp = System.currentTimeMillis(), latitude = lat, longitude = lon, kind = kind, note = "$label; automatic turn exit")) }
                }
            }
            exited.forEach { activeZoneEntryBearings.remove(it) }
        }
    }

    private fun isSchoolActivityTime(): Boolean {
        val cal = java.util.Calendar.getInstance()
        val day = cal.get(java.util.Calendar.DAY_OF_WEEK)
        if (day == java.util.Calendar.SATURDAY || day == java.util.Calendar.SUNDAY) return false
        val minutes = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        // Broad weekday windows cover arrival, lunch/recess activity and dismissal without
        // assuming that every community zone follows the exact same bell schedule.
        return minutes in (7 * 60 + 30)..(9 * 60 + 30) || minutes in (11 * 60)..(13 * 60 + 30) || minutes in (14 * 60)..(16 * 60 + 30)
    }

    private fun handleZoneFact(fact: MarkerEntity, distance: Float, approaching: Boolean) {
        if (fact.id in announcedMarkerIds || !approaching || distance > ACTIVE_ZONE_RADIUS_METRES) return
        val phrase = when (fact.kind) { "community_safety_zone_start", "school_zone", "school_zone_start" -> { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value + "community"; TrackingState.rememberZone(fact.id, "community", "Community safety zone", fact.note); currentTravelBearing?.let { activeZoneEntryBearings["community"] = it }; if (isSchoolActivityTime()) "Entering community zone. School hours. Watch for children." else "Entering community zone" }; "community_safety_zone_end", "school_zone_end" -> { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value - "community"; activeZoneEntryBearings.remove("community"); "Leaving community zone" }; "senior_safety_zone_start" -> { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value + "senior"; TrackingState.rememberZone(fact.id, "senior", "Senior safety zone", fact.note); currentTravelBearing?.let { activeZoneEntryBearings["senior"] = it }; "Entering senior zone" }; "senior_safety_zone_end" -> { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value - "senior"; activeZoneEntryBearings.remove("senior"); "Leaving senior zone" }; else -> null } ?: return
        announcedMarkerIds += fact.id; speak(phrase)
    }
    private suspend fun handleRedLightCamera(fact: MarkerEntity, distance: Float, approaching: Boolean, warningMetres: Float) {
        // A newly captured marker is confirmation only, never an immediate proximity alert.
        if (fact.driveId == driveId && System.currentTimeMillis() - fact.timestamp < 120_000L) return
        // An intersection-wide warning: the capture bearing must never restrict approach direction.
        // Require movement toward the intersection (or remaining within its crossing radius).
        val inCrossing = distance <= ACTIVE_ZONE_RADIUS_METRES
        val active = distance <= warningMetres && (approaching || (inCrossing && fact.id in camerasCurrentlyInRange))
        if (active) camerasCurrentlyInRange += fact.id else camerasCurrentlyInRange -= fact.id
        TrackingState.activeRoadAlerts.value = if (camerasCurrentlyInRange.isNotEmpty()) TrackingState.activeRoadAlerts.value + "camera" else TrackingState.activeRoadAlerts.value - "camera"
        if (active && fact.id !in warnedCameraMarkerIds) {
            warnedCameraMarkerIds += fact.id
            speak("Red light camera ahead")
        }
        if (active && inCrossing && fact.id !in verifiedCameraMarkerIds) {
            verifiedCameraMarkerIds += fact.id
            TrackingState.rememberZone(fact.id, "camera", "Red-light camera here", fact.note)
            TrackingState.postDriverAlert(text = "Red light camera", kind = "red_light_camera_remove_available", markerId = fact.id)
        }
    }
    private fun parseSpeed(note: String): Int? = Regex("\\b(20|30|40|50|60|70|80|90|100|110|120)\\b").find(note)?.groupValues?.getOrNull(1)?.toIntOrNull()
    private fun speak(text: String) {
        TrackingState.postDriverAlert(text)
        if (!ttsReady) {
            pendingSpeech += text
            return
        }
        if (speechInProgress == 0) {
            val wasMusicActive = audioManager.isMusicActive
            if (wasMusicActive) {
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
                musicPausedForPrompt = true
            }
        }
        speechInProgress += 1
        mainHandler.postDelayed({
            val params = android.os.Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
            tts?.speak(text, TextToSpeech.QUEUE_ADD, params, "routecollector-" + System.currentTimeMillis())
        }, 250L)
    }
    private fun resumeMusicAfterPrompt() {
        speechInProgress = (speechInProgress - 1).coerceAtLeast(0)
        if (speechInProgress > 0 || !musicPausedForPrompt) return
        musicPausedForPrompt = false
        mainHandler.post {
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
        }
    }
    private fun stopTracking() { TrafficApiDiagnostics.stopDrive(); traffic.reset(); hereMonitor.reset(); tomTomRequest?.cancel(); TrackingState.liveSpeed.value = null; client.removeLocationUpdates(callback); val id = driveId; if (id != null) TrackingState.completedDriveId.value = id; if (id != null) scope.launch { dao.getDrive(id)?.let { dao.updateDrive(it.copy(endedAt = System.currentTimeMillis())) }; runCatching { RouteDataExporter.exportToDownloads(this@DriveTrackingService, dao, automatic = true) }.onFailure { Log.e("RouteCollectorBackup", "Automatic route backup failed", it) } }; driveId = null; currentSpeedLimit = null; overSpeedAlertActive = false; noMovementSinceElapsedRealtime = null; noMovementAnchor = null; previousMarkerDistances.clear(); markerBearingCache.clear(); TrackingState.activeDriveId.value = null; TrackingState.currentPostedSpeed.value = null; TrackingState.currentSpeedIsCollected.value = false; TrackingState.latestSpeedKph.value = null; TrackingState.gpsSpeedDiagnostic.value = null; TrackingState.latestBearingDegrees.value = null; TrackingState.activeZoneKinds.value = emptySet(); TrackingState.activeRoadAlerts.value = emptySet(); TrackingState.overSpeedActive.value = false; TrackingState.walkingAutoStopSeconds.value = null; TrackingState.hardBrakeActive.value = false; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    private fun createChannel() { getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID, "Drive tracking", NotificationManager.IMPORTANCE_LOW)) }
    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID).setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("Route Collector is recording").setContentText("GPS recording and route alerts are active").setOngoing(true).setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
    override fun onDestroy() { TrafficApiDiagnostics.stopDrive(); traffic.reset(); sensorManager.unregisterListener(this); client.removeLocationUpdates(callback); mainHandler.removeCallbacksAndMessages(null); tts?.stop(); tts?.shutdown(); scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
