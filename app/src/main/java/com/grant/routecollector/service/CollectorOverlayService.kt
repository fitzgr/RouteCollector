package com.grant.routecollector.service

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.grant.routecollector.data.AppDatabase
import com.grant.routecollector.data.DriverAlert
import com.grant.routecollector.data.MarkerEntity
import com.grant.routecollector.data.TrackingState
import com.grant.routecollector.map.IntersectionSnapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

class CollectorOverlayService : Service(), TextToSpeech.OnInitListener {
    companion object {
        const val ACTION_SHOW = "routecollector.OVERLAY_SHOW"
        const val ACTION_HIDE = "routecollector.OVERLAY_HIDE"
        private const val PREFS = "routecollector_overlay"
        private const val PREF_VISUAL_ALERTS = "visual_alerts_enabled"
        private const val PREF_CAMERA_WARNING_METRES = "red_light_camera_warning_metres"
        private const val PREF_SPEED_TOLERANCE_PREFIX = "speed_tolerance_"
        private const val SPEED_INFERENCE_OFFSET_KPH = 8f
        private const val MIN_INFERENCE_SPEED_KPH = 25f
        private val SPEED_OPTIONS = (30..110 step 10).toList()
        private const val OVERLAP_RADIUS_METRES = 120f
        private const val DEER_PAIR_MAX_METRES = 20_000f
        private const val DEER_REVERSE_MIN_DEGREES = 120f
        private const val ZONE_DELETE_PAIR_MAX_METRES = 20_000f
    }

    private lateinit var windowManager: WindowManager
    private lateinit var audioManager: AudioManager
    private var overlayView: View? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dao by lazy { AppDatabase.get(this).dao() }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var visualAlertsEnabled = true
    private var visualAlertView: TextView? = null
    private var speedStatusView: TextView? = null
    private var speedStatusRow: LinearLayout? = null
    private var speedClearButton: Button? = null
    private var speedTypeSpinner: Spinner? = null
    private var musicPausedForPrompt = false
    private var settingsPanel: LinearLayout? = null
    private var speedMarkerPanel: LinearLayout? = null
    private var verificationActions: LinearLayout? = null
    private var activeZonesPanel: LinearLayout? = null
    private var speedSpinner: Spinner? = null
    private var speedMarkerButton: Button? = null
    private var activeVerificationMarkerId: Long? = null
    private val clearVisualAlert = Runnable { visualAlertView?.visibility = View.GONE }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        visualAlertsEnabled = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_VISUAL_ALERTS, true)
        tts = TextToSpeech(this, this)
        scope.launch { TrackingState.driverAlert.collect { alert -> if (alert != null) mainHandler.post { handleDriverAlert(alert) } } }
        scope.launch { combine(TrackingState.currentPostedSpeed, TrackingState.latestSpeedKph, TrackingState.liveSpeed, TrackingState.currentSpeedIsCollected) { posted, actual, _, _ -> posted to actual }.collect { (posted, actual) -> mainHandler.post { updateSpeedStatus(posted, actual); refreshActiveZones() } } }
        scope.launch { TrackingState.activeZoneKinds.collect { mainHandler.post { refreshActiveZones() } } }
        scope.launch { TrackingState.activeRoadAlerts.collect { alerts -> mainHandler.post { refreshCameraFlash("camera" in alerts) } } }
    }

    private var cameraFlashAnimator: ObjectAnimator? = null
    private var cameraButton: Button? = null

    private fun refreshCameraFlash(active: Boolean) {
        val button = cameraButton ?: return
        if (!active) { cameraFlashAnimator?.cancel(); cameraFlashAnimator = null; button.alpha = 1f; return }
        if (cameraFlashAnimator != null) return
        cameraFlashAnimator = ObjectAnimator.ofFloat(button, View.ALPHA, 1f, 0.25f).apply {
            duration = 450L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.CANADA
            tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() { override fun onStart(utteranceId: String?) = Unit; override fun onError(utteranceId: String?) { resumeMusicAfterPrompt() }; override fun onDone(utteranceId: String?) { resumeMusicAfterPrompt() } })
            ttsReady = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int { when (intent?.action) { ACTION_HIDE -> stopSelf(); else -> showOverlay() }; return START_NOT_STICKY }

    private fun showOverlay() {
        if (overlayView != null) return
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(12, 8, 12, 8); setBackgroundColor(0xE6202124.toInt()) }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val title = TextView(this).apply { text = "Route Collector"; setTextColor(0xFFFFFFFF.toInt()); textSize = 14f; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        val settings = Button(this).apply { text = "⚙" }
        val hide = Button(this).apply { text = "History"; setOnClickListener { acknowledge("Open Route Collector for drive history") } }
        titleRow.addView(title); titleRow.addView(settings); titleRow.addView(hide)
        speedStatusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        speedStatusView = TextView(this).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 16f; setPadding(6, 6, 6, 6); text = "Pending   --"; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
        speedClearButton = Button(this).apply { text = "Clear"; visibility = View.GONE; setOnClickListener { clearSpeedZone() } }
        speedStatusRow?.addView(speedStatusView); speedStatusRow?.addView(speedClearButton)
        activeZonesPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        visualAlertView = TextView(this).apply { visibility = View.GONE; setTextColor(0xFFFFFFFF.toInt()); setBackgroundColor(0xFF37474F.toInt()); setPadding(10, 7, 10, 7); textSize = 13f }
        verificationActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; visibility = View.GONE
            addView(Button(this@CollectorOverlayService).apply { text = "Remove camera"; setOnClickListener { removeVerifiedCamera() } })
        }
        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val redLightCamera = Button(this).apply { text = "🚦 📷"; contentDescription = "Red light camera"; setOnClickListener { markRedLightCamera() } }
        cameraButton = redLightCamera
        refreshCameraFlash("camera" in TrackingState.activeRoadAlerts.value)
        val speedMarker = Button(this).apply { text = "Speed"; contentDescription = "Speed marker" }
        speedMarkerButton = speedMarker
        val deer = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            minimumWidth = 62
            minimumHeight = 62
            setPadding(8, 8, 8, 8)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(0xFFFFD600.toInt())
                setStroke(3, Color.BLACK)
                cornerRadius = 4f
            }
            rotation = 45f
            contentDescription = "Deer crossing"
            isClickable = true
            isFocusable = true
            addView(TextView(this@CollectorOverlayService).apply {
                text = "🦌"
                textSize = 23f
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
                rotation = -45f
            })
            setOnClickListener { markDeerZoneEntering() }
        }
        quickRow.addView(redLightCamera); quickRow.addView(deer); quickRow.addView(speedMarker)
        val communityRow = buildZoneRow("Community safety zone", { saveRoadFact("community_safety_zone_start", "Community safety zone start") { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value + "community"; acknowledge("Community safety start marked") } }, { saveRoadFact("community_safety_zone_end", "Community safety zone end") { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value - "community"; acknowledge("Community safety end marked") } })
        val seniorRow = buildZoneRow("Senior safety zone", { saveRoadFact("senior_safety_zone_start", "Senior safety zone start") { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value + "senior"; acknowledge("Senior safety start marked") } }, { saveRoadFact("senior_safety_zone_end", "Senior safety zone end") { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value - "senior"; acknowledge("Senior safety end marked") } })
        val undo = Button(this).apply { text = "↶ Undo"; setOnClickListener { undoLatestMarker() } }
        speedMarkerPanel = buildSpeedMarkerPanel(); settingsPanel = buildSettingsPanel()
        speedMarker.setOnClickListener { if (speedMarkerPanel?.visibility != View.VISIBLE) selectCurrentPostedSpeed(); speedMarkerPanel?.visibility = if (speedMarkerPanel?.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        settings.setOnClickListener { settingsPanel?.visibility = if (settingsPanel?.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        panel.addView(titleRow); panel.addView(speedStatusRow)
        val ticker = TextView(this).apply {
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            maxWidth = (260 * resources.displayMetrics.density).toInt()
            visibility = View.GONE
        }

        scope.launch(Dispatchers.Main) {
            com.grant.routecollector.integration.TrafficAlerts.ticker.collect {
                ticker.text = it
                ticker.visibility = if (it.isEmpty()) View.GONE else View.VISIBLE
            }
        }
        panel.addView(activeZonesPanel); panel.addView(visualAlertView); panel.addView(verificationActions); panel.addView(quickRow); panel.addView(speedMarkerPanel); panel.addView(ticker); panel.addView(communityRow); panel.addView(seniorRow); panel.addView(undo); panel.addView(settingsPanel)
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; x = 12; y = 100 }
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f
        panel.setOnTouchListener { _, event -> when (event.action) { MotionEvent.ACTION_DOWN -> { startX = params.x; startY = params.y; touchX = event.rawX; touchY = event.rawY; false }; MotionEvent.ACTION_MOVE -> { params.x = startX - (event.rawX - touchX).toInt(); params.y = startY + (event.rawY - touchY).toInt(); windowManager.updateViewLayout(panel, params); true }; else -> false } }
        overlayView = panel; windowManager.addView(panel, params); updateSpeedStatus(TrackingState.currentPostedSpeed.value, TrackingState.latestSpeedKph.value); refreshActiveZones()
    }

    private fun buildZoneRow(label: String, onStart: () -> Unit, onEnd: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(TextView(this@CollectorOverlayService).apply { text = label; setTextColor(0xFFFFFFFF.toInt()); textSize = 12f; gravity = Gravity.CENTER_VERTICAL; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) })
        addView(Button(this@CollectorOverlayService).apply { text = "▶"; contentDescription = "$label start"; setOnClickListener { onStart() } })
        addView(Button(this@CollectorOverlayService).apply { text = "■"; contentDescription = "$label end"; setOnClickListener { onEnd() } })
    }

    private fun refreshActiveZones() {
        val panel = activeZonesPanel ?: return; panel.removeAllViews(); val posted = TrackingState.currentPostedSpeed.value; val kinds = TrackingState.activeZoneKinds.value
        if (posted == null && kinds.isEmpty()) { panel.visibility = View.GONE; return }
        panel.visibility = View.VISIBLE; panel.addView(TextView(this).apply { text = "Active zones"; setTextColor(0xFFB8E986.toInt()); textSize = 11f })
        if ("community" in kinds) panel.addView(activeZoneRow("Community safety", { clearSafetyZone("community") }, { deleteNearestSafetyZone("community") }))
        if ("senior" in kinds) panel.addView(activeZoneRow("Senior safety", { clearSafetyZone("senior") }, { deleteNearestSafetyZone("senior") }))
    }

    private fun activeZoneRow(label: String, onClear: () -> Unit, onDelete: (() -> Unit)?) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(TextView(this@CollectorOverlayService).apply { text = label; setTextColor(0xFFFFFFFF.toInt()); textSize = 12f; gravity = Gravity.CENTER_VERTICAL; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) })
        addView(Button(this@CollectorOverlayService).apply { text = "Clear"; setOnClickListener { onClear() } })
        if (onDelete != null) addView(Button(this@CollectorOverlayService).apply { text = "Delete"; setOnClickListener { onDelete() } })
    }

    private fun clearSpeedZone() { startService(Intent(this, DriveTrackingService::class.java).apply { action = DriveTrackingService.ACTION_CLEAR_SPEED_ZONE }); acknowledge("Posted speed cleared") }
    private fun clearSafetyZone(type: String) {
        val kind = if (type == "community") "community_safety_zone_end" else "senior_safety_zone_end"; val note = if (type == "community") "Community safety zone end" else "Senior safety zone end"
        saveRoadFact(kind, note) { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value - type; acknowledge(if (type == "community") "Community safety zone cleared" else "Senior safety zone cleared") }
    }

    private fun deleteNearestSafetyZone(type: String) {
        val lat = TrackingState.latestLat.value ?: run { acknowledge("Waiting for GPS"); return }; val lon = TrackingState.latestLon.value ?: run { acknowledge("Waiting for GPS"); return }
        scope.launch {
            val markers = if (type == "community") dao.getCommunitySafetyZoneMarkers() else dao.getSeniorSafetyZoneMarkers()
            if (markers.isEmpty()) { launch(Dispatchers.Main) { acknowledge("No ${if (type == "community") "community" else "senior"} safety zone found") }; return@launch }
            fun distance(a: MarkerEntity, bLat: Double, bLon: Double): Float { val out = FloatArray(1); Location.distanceBetween(a.latitude, a.longitude, bLat, bLon, out); return out[0] }
            val nearest = markers.minByOrNull { distance(it, lat, lon) } ?: return@launch
            val counterpartKind = if (nearest.kind.endsWith("_start")) nearest.kind.removeSuffix("_start") + "_end" else nearest.kind.removeSuffix("_end") + "_start"
            val counterpart = markers.filter { it.kind == counterpartKind }.minByOrNull { distance(it, nearest.latitude, nearest.longitude) }?.takeIf { distance(it, nearest.latitude, nearest.longitude) <= ZONE_DELETE_PAIR_MAX_METRES }
            dao.deleteMarker(nearest.id); counterpart?.let { dao.deleteMarker(it.id) }
            launch(Dispatchers.Main) { TrackingState.activeZoneKinds.value = TrackingState.activeZoneKinds.value - type; acknowledge("${if (type == "community") "Community" else "Senior"} safety zone deleted") }
        }
    }

    private fun markDeerZoneEntering() {
        val driveId = TrackingState.activeDriveId.value ?: run { acknowledge("No active drive"); return }
        scope.launch {
            val point = dao.latestPoint(driveId); if (point == null) { launch(Dispatchers.Main) { acknowledge("Waiting for GPS") }; return@launch }
            val bearing = TrackingState.latestBearingDegrees.value
            val existing = dao.getDeerZoneMarkers()
            val note = "Deer zone entering; bearing=${bearing?.roundToInt() ?: -1}"
            dao.insertMarker(MarkerEntity(driveId = driveId, timestamp = System.currentTimeMillis(), latitude = point.latitude, longitude = point.longitude, kind = "deer_zone_enter", note = note))
            val paired = if (bearing == null) false else existing.any { candidate ->
                val saved = parseBearing(candidate.note) ?: return@any false
                val out = FloatArray(1); Location.distanceBetween(point.latitude, point.longitude, candidate.latitude, candidate.longitude, out)
                out[0] <= DEER_PAIR_MAX_METRES && bearingDifference(bearing, saved) >= DEER_REVERSE_MIN_DEGREES
            }
            launch(Dispatchers.Main) { if (paired) { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90).apply { startTone(ToneGenerator.TONE_PROP_BEEP2, 220); mainHandler.postDelayed({ release() }, 300) }; acknowledge("Deer zone captured") } else acknowledge("Deer zone marked") }
        }
    }

    private fun parseBearing(note: String): Float? = Regex("bearing=(-?\\d+)").find(note)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.takeIf { it >= 0f }
    private fun bearingDifference(a: Float, b: Float): Float { val aa = ((a % 360f) + 360f) % 360f; val bb = ((b % 360f) + 360f) % 360f; val raw = abs(aa - bb); return if (raw > 180f) 360f - raw else raw }

    private fun buildSpeedMarkerPanel(): LinearLayout {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(8, 6, 8, 6); setBackgroundColor(0xFF151618.toInt()) }
        panel.addView(TextView(this).apply { text = "Speed marker — choose values, then tap Set at the GPS point"; setTextColor(0xFFFFFFFF.toInt()); textSize = 12f })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; val speeds = SPEED_OPTIONS
        val localSpeedSpinner = Spinner(this).apply { adapter = ArrayAdapter(this@CollectorOverlayService, android.R.layout.simple_spinner_dropdown_item, speeds.map { "$it km/h" }); setSelection(speeds.indexOf(60)); prompt = "Speed" }; speedSpinner = localSpeedSpinner
        val typeSpinner = Spinner(this).apply { adapter = ArrayAdapter(this@CollectorOverlayService, android.R.layout.simple_spinner_dropdown_item, listOf("Zone begins", "Advance sign")); setSelection(0); prompt = "Marker type" }; speedTypeSpinner = typeSpinner
        val submit = Button(this).apply {
            text = "Set"
            setOnClickListener {
                val speed = speeds[localSpeedSpinner.selectedItemPosition]
                val advance = typeSpinner.selectedItemPosition == 1
                val kind = if (advance) "speed_advance" else "speed"
                val note = if (advance) "Speed limit $speed advance sign" else "Speed limit $speed"
                saveRoadFact(kind, note) {
                    if (!advance) {
                        TrackingState.currentPostedSpeed.value = speed
                        TrackingState.currentSpeedIsCollected.value = true
                    }
                    acknowledge(
                        if (advance) "$speed kilometre advance sign marked"
                        else "$speed kilometre zone start marked"
                    )
                    // After an advance marker is saved, expect the next marker to begin the zone.
                    if (advance) typeSpinner.setSelection(0)
                }
            }
        }
        row.addView(localSpeedSpinner, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)); row.addView(typeSpinner, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)); row.addView(submit); panel.addView(row); return panel
    }

    // A driver travelling about 8 km/h above the limit should see that limit suggested:
    // for example, an observed 58 km/h suggests a 50 km/h sign.
    private fun inferSpeedLimit(actualKph: Float?): Int? {
        if (actualKph == null || !actualKph.isFinite() || actualKph < MIN_INFERENCE_SPEED_KPH) return null
        return (((actualKph - SPEED_INFERENCE_OFFSET_KPH) / 10f).roundToInt() * 10).coerceIn(30, 110)
    }

    private fun refreshSpeedMarkerSuggestion(actualKph: Float?) {
        val suggested = inferSpeedLimit(actualKph)
        speedMarkerButton?.apply {
            text = if (suggested == null) "Speed" else "Speed\n≈$suggested km/h"
            contentDescription = if (suggested == null) "Speed marker"
                else "Speed marker, suggested speed limit $suggested kilometres per hour"
        }
    }

    private fun selectCurrentPostedSpeed() {
        // Only pick a new default when opening the marker controls; don't overwrite
        // an explicit dropdown selection while the driver is setting a marker.
        val suggested = inferSpeedLimit(TrackingState.latestSpeedKph.value)
        val fallback = TrackingState.currentPostedSpeed.value?.takeIf { it in SPEED_OPTIONS } ?: 60
        speedSpinner?.setSelection(SPEED_OPTIONS.indexOf(suggested ?: fallback))
        speedTypeSpinner?.setSelection(0)
    }

    private fun buildSettingsPanel(): LinearLayout {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE); val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(8, 8, 8, 8); setBackgroundColor(0xFF151618.toInt()) }
        val visualAlerts = Button(this).apply { text = if (visualAlertsEnabled) "Visual alerts: ON" else "Visual alerts: OFF"; setOnClickListener { visualAlertsEnabled = !visualAlertsEnabled; prefs.edit().putBoolean(PREF_VISUAL_ALERTS, visualAlertsEnabled).apply(); text = if (visualAlertsEnabled) "Visual alerts: ON" else "Visual alerts: OFF"; if (!visualAlertsEnabled) { mainHandler.removeCallbacks(clearVisualAlert); visualAlertView?.visibility = View.GONE } else showVisualAlert("Visual alerts enabled") } }
        val cameraLabel = TextView(this).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 12f }
        fun refreshCameraDistance() { cameraLabel.text = "Camera warning: ${prefs.getInt(PREF_CAMERA_WARNING_METRES, 200)} m" }
        refreshCameraDistance()
        val cameraRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; cameraRow.addView(Button(this).apply { text = "−50"; setOnClickListener { val value = (prefs.getInt(PREF_CAMERA_WARNING_METRES, 200) - 50).coerceAtLeast(100); prefs.edit().putInt(PREF_CAMERA_WARNING_METRES, value).apply(); refreshCameraDistance() } }); cameraRow.addView(Button(this).apply { text = "+50"; setOnClickListener { val value = (prefs.getInt(PREF_CAMERA_WARNING_METRES, 200) + 50).coerceAtMost(500); prefs.edit().putInt(PREF_CAMERA_WARNING_METRES, value).apply(); refreshCameraDistance() } })
        val toleranceTitle = TextView(this).apply { text = "Over-speed warning"; setTextColor(0xFFFFFFFF.toInt()); textSize = 12f }; val toleranceSpeeds = SPEED_OPTIONS
        val toleranceSpeed = Spinner(this).apply { adapter = ArrayAdapter(this@CollectorOverlayService, android.R.layout.simple_spinner_dropdown_item, toleranceSpeeds.map { "$it km/h" }); setSelection(toleranceSpeeds.indexOf(80)) }
        val toleranceLabel = TextView(this).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 12f }
        fun selectedToleranceSpeed() = toleranceSpeeds[toleranceSpeed.selectedItemPosition]
        fun refreshTolerance() { val speed = selectedToleranceSpeed(); toleranceLabel.text = "$speed zone tolerance: +${getSpeedTolerance(speed)} km/h" }
        toleranceSpeed.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener { override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) { refreshTolerance() }; override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit })
        val toleranceRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; toleranceRow.addView(Button(this).apply { text = "−1"; setOnClickListener { val speed = selectedToleranceSpeed(); setSpeedTolerance(speed, (getSpeedTolerance(speed) - 1).coerceAtLeast(0)); refreshTolerance(); updateSpeedStatus(TrackingState.currentPostedSpeed.value, TrackingState.latestSpeedKph.value) } }); toleranceRow.addView(Button(this).apply { text = "+1"; setOnClickListener { val speed = selectedToleranceSpeed(); setSpeedTolerance(speed, (getSpeedTolerance(speed) + 1).coerceAtMost(20)); refreshTolerance(); updateSpeedStatus(TrackingState.currentPostedSpeed.value, TrackingState.latestSpeedKph.value) } }); refreshTolerance()
        val export = Button(this).apply { text = "Export route data"; setOnClickListener { exportRouteData() } }; panel.addView(visualAlerts); panel.addView(cameraLabel); panel.addView(cameraRow); panel.addView(toleranceTitle); panel.addView(toleranceSpeed); panel.addView(toleranceLabel); panel.addView(toleranceRow); panel.addView(export); return panel
    }

    private fun defaultTolerance(speed: Int) = if (speed >= 100) 9 else 8
    private fun getSpeedTolerance(speed: Int) = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("$PREF_SPEED_TOLERANCE_PREFIX$speed", defaultTolerance(speed))
    private fun setSpeedTolerance(speed: Int, tolerance: Int) { getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("$PREF_SPEED_TOLERANCE_PREFIX$speed", tolerance).apply() }
    private fun updateSpeedStatus(posted: Int?, actual: Float?) { refreshSpeedMarkerSuggestion(actual); val view = speedStatusView ?: return; val actualRounded = actual?.roundToInt(); val tolerance = posted?.let { getSpeedTolerance(it) }; val warning = posted != null && actualRounded != null && tolerance != null && actualRounded > posted + tolerance; view.text = buildString { if (warning) append("⚠  "); append(posted?.let { "${if (TrackingState.currentSpeedIsCollected.value) "Collected" else "Posted"} $it" } ?: "Pending"); append("   "); append(TrackingState.liveSpeed.value?.label() ?: "--"); if (posted != null && tolerance != null) append("   +$tolerance") }; view.setTextColor(if (warning) 0xFFFFB74D.toInt() else 0xFFFFFFFF.toInt()); speedClearButton?.visibility = if (posted != null) View.VISIBLE else View.GONE }

    private fun saveRoadFact(kind: String, note: String, onSaved: () -> Unit = {}) {
        val driveId = TrackingState.activeDriveId.value ?: run { acknowledge("No active drive"); return }; scope.launch { val point = dao.latestPoint(driveId); if (point == null) { launch(Dispatchers.Main) { acknowledge("Waiting for GPS") }; return@launch }; removeOverlappingBoundaryMarkers(kind, point.latitude, point.longitude); dao.insertMarker(MarkerEntity(driveId = driveId, timestamp = System.currentTimeMillis(), latitude = point.latitude, longitude = point.longitude, kind = kind, note = note)); launch(Dispatchers.Main) { onSaved() } }
    }
    private suspend fun removeOverlappingBoundaryMarkers(kind: String, lat: Double, lon: Double) { if (kind !in setOf("speed", "speed_advance", "community_safety_zone_start", "community_safety_zone_end", "senior_safety_zone_start", "senior_safety_zone_end")) return; val latDelta = OVERLAP_RADIUS_METRES / 111_320.0; val lonDelta = OVERLAP_RADIUS_METRES / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.2)); dao.markersOfKindInBox(kind, lat - latDelta, lat + latDelta, lon - lonDelta, lon + lonDelta).forEach { existing -> val result = FloatArray(1); Location.distanceBetween(lat, lon, existing.latitude, existing.longitude, result); if (result[0] <= OVERLAP_RADIUS_METRES) dao.deleteMarker(existing.id) } }
    private fun markRedLightCamera() { val driveId = TrackingState.activeDriveId.value ?: run { acknowledge("No active drive"); return }; scope.launch { val point = dao.latestPoint(driveId); if (point == null) { launch(Dispatchers.Main) { acknowledge("Waiting for GPS") }; return@launch }; launch(Dispatchers.Main) { showVisualAlert("Finding nearest intersection…") }; val snap = IntersectionSnapper.findNearestIntersection(android.location.Geocoder(this@CollectorOverlayService), point.latitude, point.longitude); val latitude = snap?.latitude ?: point.latitude; val longitude = snap?.longitude ?: point.longitude; val note = if (snap != null) "Red light camera — ${snap.intersectionName}; observed ${point.latitude},${point.longitude}" else "Red light camera — intersection not confirmed; observed ${point.latitude},${point.longitude}"; dao.insertMarker(MarkerEntity(driveId = driveId, timestamp = System.currentTimeMillis(), latitude = latitude, longitude = longitude, kind = "red_light_camera", note = note)); launch(Dispatchers.Main) { acknowledge(if (snap != null) "Red light camera snapped to ${snap.intersectionName}" else "Red light camera marked. Intersection not confirmed") } } }
    private fun undoLatestMarker() { val driveId = TrackingState.activeDriveId.value ?: run { acknowledge("No active drive"); return }; scope.launch { val deleted = dao.deleteLatestMarker(driveId); launch(Dispatchers.Main) { acknowledge(if (deleted > 0) "Last marker removed" else "No marker to remove") } } }
    private fun handleDriverAlert(alert: DriverAlert) {
        showVisualAlert(alert.text)
        if (alert.kind == "red_light_camera_remove_available" && alert.markerId != null) {
            activeVerificationMarkerId = alert.markerId
            verificationActions?.visibility = View.VISIBLE
            mainHandler.postDelayed({
                if (activeVerificationMarkerId == alert.markerId) { activeVerificationMarkerId = null; verificationActions?.visibility = View.GONE }
            }, 12_000L)
        }
    }
    private fun removeVerifiedCamera() { val markerId = activeVerificationMarkerId ?: return; activeVerificationMarkerId = null; verificationActions?.visibility = View.GONE; scope.launch { val deleted = dao.deleteMarker(markerId); launch(Dispatchers.Main) { acknowledge(if (deleted > 0) "Red light camera removed" else "Camera marker not found") } } }
    private fun acknowledge(text: String) {
        TrackingState.postDriverAlert(text)
        startService(Intent(this, DriveTrackingService::class.java).apply {
            action = DriveTrackingService.ACTION_SPEAK
            putExtra(DriveTrackingService.EXTRA_SPEAK_TEXT, text)
        })
    }
    private fun resumeMusicAfterPrompt() {
        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }; audioFocusRequest = null
        if (!musicPausedForPrompt) return
        musicPausedForPrompt = false
        mainHandler.post {
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
        }
    }
    private fun showVisualAlert(text: String) { if (!visualAlertsEnabled) return; visualAlertView?.apply { this.text = text; visibility = View.VISIBLE }; mainHandler.removeCallbacks(clearVisualAlert); mainHandler.postDelayed(clearVisualAlert, 4_000L) }
    private fun requestTransientAudioFocus() { audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }; val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).setOnAudioFocusChangeListener { }.build(); audioFocusRequest = request; audioManager.requestAudioFocus(request) }

    private fun exportRouteData() { scope.launch { try { val root = JSONObject().put("format", "routecollector-export-v1").put("exportedAt", System.currentTimeMillis()); val drives = JSONArray(); dao.getAllDrives().forEach { d -> drives.put(JSONObject().put("id", d.id).put("startedAt", d.startedAt).put("endedAt", d.endedAt).put("title", d.title)) }; val points = JSONArray(); dao.getAllPoints().forEach { p -> points.put(JSONObject().put("id", p.id).put("driveId", p.driveId).put("timestamp", p.timestamp).put("latitude", p.latitude).put("longitude", p.longitude).put("accuracyMetres", p.accuracyMetres).put("speedMps", p.speedMps)) }; val markers = JSONArray(); dao.getAllMarkers().forEach { m -> markers.put(JSONObject().put("id", m.id).put("driveId", m.driveId).put("timestamp", m.timestamp).put("latitude", m.latitude).put("longitude", m.longitude).put("kind", m.kind).put("note", m.note)) }; root.put("drives", drives).put("points", points).put("markers", markers); val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CANADA).format(Date()); val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "routecollector-$stamp.json"); put(MediaStore.Downloads.MIME_TYPE, "application/json"); put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS) }; val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create export"); contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(root.toString(2)) } ?: error("Could not open export"); launch(Dispatchers.Main) { acknowledge("Route data exported to Downloads") } } catch (_: Exception) { launch(Dispatchers.Main) { acknowledge("Route data export failed") } } } }

    override fun onDestroy() { cameraFlashAnimator?.cancel(); cameraFlashAnimator = null; cameraButton = null; mainHandler.removeCallbacksAndMessages(null); overlayView?.let { windowManager.removeView(it) }; overlayView = null; visualAlertView = null; speedStatusView = null; speedStatusRow = null; speedClearButton = null; activeZonesPanel = null; speedSpinner = null; speedTypeSpinner = null; speedMarkerButton = null; tts?.stop(); tts?.shutdown(); audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }; scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
