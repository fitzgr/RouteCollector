package com.grant.routecollector.ui

import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.media.AudioManager
import android.media.ToneGenerator
import android.content.Context
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.grant.routecollector.integration.DriveBuddyShadowClient
import com.grant.routecollector.integration.DriveBuddyShadowClient.TelemetrySnapshot
import com.grant.routecollector.integration.ReceiverBackoff
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val driverStreams = listOf("driverMonitoringState", "driverStateV2", "deviceState")
private val parkedStreams = listOf("carState", "selfdriveState")

private fun playDrowsinessAlarm(message: String, speak: (String) -> Unit) {
    val handler = Handler(Looper.getMainLooper())
    val tone = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 100) }.getOrNull()
    if (tone == null) {
        speak(message)
        return
    }
    runCatching { tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 550) }
    handler.postDelayed({
        runCatching { tone.release() }
        speak(message)
    }, 650L)
}
private val driverTime = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.of("America/Toronto"))

internal data class DriverConsoleSample(val stream: String, val sample: TelemetrySnapshot)
internal fun retainDriverSamples(history: List<DriverConsoleSample>, next: DriverConsoleSample): List<DriverConsoleSample> {
    if (history.lastOrNull { it.stream == next.stream }?.sample?.capturedAtMs == next.sample.capturedAtMs) return history
    return (history + next).takeLast(30)
}

internal fun driverPolicySummary(fields: Map<String, String>): String {
    fun bool(key: String) = when (fields[key]) { "true" -> "Yes"; "false" -> "No"; else -> "?" }
    val policy = fields["activePolicy"]
    val awareness = fields[when (policy) {
        "vision" -> "visionPolicyState.awarenessPercent"
        "wheeltouch" -> "wheeltouchPolicyState.awarenessPercent"
        else -> ""
    }]?.toIntOrNull()?.takeIf { it in 0..100 }?.let { "$it%" } ?: "?"
    val level = fields["alertLevel"]?.takeIf { it in setOf("none", "one", "two", "three") } ?: "?"
    val reasons = listOf("pose", "eye", "phone").filter { fields["visionPolicyState.distractedTypes.$it"] == "true" }
    return "Awareness $awareness | Alert $level | Face " + bool("visionPolicyState.faceDetected") +
        " | Distracted " + bool("visionPolicyState.isDistracted") +
        if (reasons.isEmpty()) "" else " (" + reasons.joinToString(", ") + ")"
}

@Composable
internal fun DriverMonitoringConsole(endpoint: String, token: String, driving: Boolean, speedKph: Float?,
                                      onAttentionWarning: (String) -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("drivebuddy_attention", Context.MODE_PRIVATE) }
    var awarenessThreshold by remember(preferences) { mutableIntStateOf(preferences.getInt("awareness_threshold", DriverAttentionDefaults.AWARENESS)
        .coerceIn(DriverAttentionDefaults.MIN_AWARENESS, DriverAttentionDefaults.MAX_AWARENESS)) }
    var eyeDelay by remember(preferences) { mutableIntStateOf(preferences.getInt("eye_delay_seconds", DriverAttentionDefaults.EYE_DELAY_SECONDS)
        .coerceIn(DriverAttentionDefaults.MIN_EYE_DELAY, DriverAttentionDefaults.MAX_EYE_DELAY)) }
    var enabled by remember(preferences) { mutableStateOf(preferences.getBoolean("enabled", true)) }
    val evaluator = remember(endpoint, token) { DriverAttentionWarnings() }
    val drowsinessEvaluator = remember(endpoint, token) { DrowsinessDetector() }
    val testEvaluator = remember(endpoint, token) { DrowsinessDetector() }
    var liveDrowsiness by remember { mutableStateOf(DrowsinessReading()) }
    var testReading by remember { mutableStateOf(DrowsinessReading()) }
    var testArmed by remember { mutableStateOf(false) }
    var parkConfirmed by remember { mutableStateOf(false) }
    var testStartedAt by remember { mutableLongStateOf(0L) }
    var testResult by remember { mutableStateOf("") }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val warningCallback by rememberUpdatedState(onAttentionWarning)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val configured = (endpoint.startsWith("http://") || endpoint.startsWith("https://")) &&
        endpoint.endsWith("/v1/advisory") && token.length >= 16
    val latest = remember(endpoint, token) { mutableStateMapOf<String, TelemetrySnapshot>() }
    val statuses = remember(endpoint, token) { mutableStateMapOf<String, String>() }
    var history by remember(endpoint, token) { mutableStateOf(emptyList<DriverConsoleSample>()) }
    var open by remember { mutableStateOf(false) }
    val moving = driving && speedKph?.let { it.isFinite() && it > 1f } == true
    val policySample = latest["driverMonitoringState"]
    LaunchedEffect(policySample, moving, enabled, awarenessThreshold, eyeDelay) {
        evaluator.evaluate(policySample, moving && enabled, awarenessThreshold, eyeDelay, System.currentTimeMillis())
            ?.let(warningCallback)
    }
    val modelSample = latest["driverStateV2"]
    val side = driverModelSide(policySample, now)
    val parkedReady = open && canRunParkedTest(latest["carState"], latest["selfdriveState"], speedKph, now)
    LaunchedEffect(configured, moving, open) {
        if (configured && (moving || open)) {
            while (true) {
                now = System.currentTimeMillis()
                delay(250L)
            }
        }
    }
    LaunchedEffect(modelSample, side, moving, enabled, now) {
        val result = drowsinessEvaluator.evaluate(modelSample, side, moving && enabled, System.currentTimeMillis())
        liveDrowsiness = result
        if (result.triggered) playDrowsinessAlarm(DROWSINESS_WARNING, warningCallback)
    }
    LaunchedEffect(modelSample, side, parkedReady, testArmed, parkConfirmed, open, now) {
        val safe = open && parkConfirmed && canRunParkedTest(
            latest["carState"], latest["selfdriveState"], speedKph, System.currentTimeMillis())
        if (!safe) {
            if (testArmed) testResult = "Test stopped: vehicle or connection no longer confirmed stationary."
            testArmed = false
            parkConfirmed = false
        }
        if (testArmed && SystemClock.elapsedRealtime() - testStartedAt >= 15_000L) {
            testArmed = false
            testResult = "Test timed out. Ensure the camera sees your face; no alarm was confirmed."
        }
        val result = testEvaluator.evaluate(modelSample, side, safe && testArmed, System.currentTimeMillis())
        testReading = result
        if (result.triggered && safe && testArmed) {
            testResult = "Alert triggered after " + formatDriverValue("duration", (result.durationMs / 1000.0).toString()) + " s of sampled closure."
            testArmed = false
            playDrowsinessAlarm("Test. $DROWSINESS_WARNING", warningCallback)
        }
    }
    (driverStreams + parkedStreams).forEach { stream ->
        key(stream) {
            val subscribe = configured && (stream !in parkedStreams && stream != "deviceState" || open)
            val intervalMs = when {
                stream == "driverStateV2" && (moving || open) -> 250L
                stream in parkedStreams -> 400L
                stream == "driverMonitoringState" && (moving || open) -> 500L
                else -> 1000L
            }
            LaunchedEffect(endpoint, token, lifecycle, subscribe, intervalMs) {
                if (!subscribe) return@LaunchedEffect
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    val client = DriveBuddyShadowClient(endpoint, token)
                    val backoff = ReceiverBackoff(intervalMs)
                    try {
                        while (true) {
                            val start = SystemClock.elapsedRealtime()
                            var reached = false
                            try {
                                val sample = withContext(Dispatchers.IO) {
                                    if (stream == "carState") client.readTelemetry() else client.readAuxTelemetry(stream)
                                }
                                reached = true
                                val fresh = sample?.takeIf { it.isFresh(System.currentTimeMillis()) }
                                statuses[stream] = when {
                                    sample == null -> "No sample"
                                    fresh == null -> "Stale"
                                    else -> "Live"
                                }
                                if (fresh == null) latest.remove(stream) else {
                                    latest[stream] = fresh
                                    if (stream in driverStreams) history = retainDriverSamples(history, DriverConsoleSample(stream, fresh))
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                latest.remove(stream)
                                statuses[stream] = if (e.message == "HTTP 404") "Receiver update needed" else "Unavailable"
                            }
                            val interval = backoff.nextDelay(reached)
                            delay((interval - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(100L))
                        }
                    } finally {
                        latest.remove(stream)
                        statuses.remove(stream)
                    }
                }
            }
        }
    }
    val policy = latest["driverMonitoringState"]?.fields
    Surface(Modifier.fillMaxWidth().clickable(onClick = { open = true }),
        color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Driver monitoring", style = MaterialTheme.typography.labelMedium)
                Text("Tap for live monitor",
                    style = MaterialTheme.typography.labelSmall)
            }
            Text(if (!configured) "Configure Comma connection" else "Policy: " +
                (statuses[driverStreams[0]] ?: "Connecting") + " | Model: " +
                (statuses[driverStreams[1]] ?: "Connecting"),
                style = MaterialTheme.typography.labelSmall)
            if (moving && enabled) Text(
                if (liveDrowsiness.reliable) "Eye-closure advisory: sampling" else "Eye-closure advisory: insufficient data",
                style = MaterialTheme.typography.labelSmall)
            if (policy != null) Text(driverPolicySummary(policy), maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
        }
    }
    if (open) {
        AlertDialog(onDismissRequest = { open = false }, title = { Text("Driver monitoring - live") },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Drowsiness indicators", style = MaterialTheme.typography.titleMedium)
                    val model = modelSample?.takeIf { freshDriverSample(it, now) }?.fields.orEmpty()
                    val prefix = side
                    fun score(field: String): String {
                        val key = prefix?.let { "$it.$field" } ?: return "Unavailable"
                        return model[key]?.let { formatDriverValue(key, it) } ?: "Unavailable"
                    }
                    Text("Driver side: " + when (prefix) {
                        "leftDriverData" -> "Left-hand drive"
                        "rightDriverData" -> "Right-hand drive"
                        else -> "Unavailable"
                    }, style = MaterialTheme.typography.bodySmall)
                    Text("Left eye closure (blink score): " + score("leftBlinkProb"))
                    Text("Right eye closure (blink score): " + score("rightBlinkProb"))
                    Text("Sleep score: " + score("sleepProb"))
                    Text("Face confidence: " + score("faceProb"))
                    val pitch = policySample?.takeIf { freshDriverSample(it, now) }
                        ?.fields?.get("visionPolicyState.pose.pitch")
                    Text("Head pitch (native): " + (pitch?.let { formatDriverValue("pitch", it) } ?: "Unavailable"))
                    val closure = if (testArmed) testReading else liveDrowsiness
                    Text("Sampled eye closure: " + if (closure.reliable)
                        formatDriverValue("duration", (closure.durationMs / 1000.0).toString()) + " s" else "Unavailable",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("Experimental advisory: sustained high scores in both eyes; normal blinks should not trigger. Missing, uncertain or stale signals cannot establish alertness.", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Text("Parked drowsiness test", style = MaterialTheme.typography.titleSmall)
                    Text("Shift to Park, apply the parking brake and disengage cruise/openpilot. Never close your eyes while driving. Tests stop if motion or loss of fresh confirmation is detected.", style = MaterialTheme.typography.bodySmall)
                    Text(if (parkedReady) "Stationary / controls disabled" else "Waiting for fresh standstill and disabled controls", style = MaterialTheme.typography.labelMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = parkConfirmed, enabled = parkedReady && !testArmed,
                            onCheckedChange = { parkConfirmed = it })
                        Text("I am in Park with parking brake applied.")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = parkedReady && parkConfirmed && !testArmed, onClick = {
                            if (canRunParkedTest(latest["carState"], latest["selfdriveState"], speedKph, System.currentTimeMillis())) {
                                playDrowsinessAlarm("Test. $DROWSINESS_WARNING", warningCallback)
                                testResult = "Sound test requested. Confirm that you heard it."
                            }
                        }) { Text("Test sound") }
                        Button(enabled = parkedReady && parkConfirmed && side != null, onClick = {
                            if (testArmed) {
                                testArmed = false
                                testResult = "Test cancelled."
                            } else if (canRunParkedTest(latest["carState"], latest["selfdriveState"], speedKph, System.currentTimeMillis())) {
                                testStartedAt = SystemClock.elapsedRealtime()
                                testResult = "Live test armed. While parked, close both eyes briefly until alert, then reopen."
                                testArmed = true
                            }
                        }) { Text(if (testArmed) "Cancel test" else "Live detection") }
                    }
                    if (testResult.isNotBlank()) Text(testResult, style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Text("Extra attention warnings", style = MaterialTheme.typography.titleSmall)
                    Text("Keep attention on the road; adjust settings when safely parked.", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Audible advisory")
                        Switch(checked = enabled, onCheckedChange = {
                            enabled = it
                            preferences.edit().putBoolean("enabled", it).apply()
                        })
                    }
                    Text("Awareness threshold: $awarenessThreshold% (higher = earlier)", style = MaterialTheme.typography.bodyMedium)
                    Slider(value = awarenessThreshold.toFloat(), onValueChange = {
                        awarenessThreshold = it.roundToInt()
                        preferences.edit().putInt("awareness_threshold", awarenessThreshold).apply()
                    }, enabled = enabled, valueRange = 30f..90f, steps = 11)
                    Text("Eye-distraction delay: ${eyeDelay}s (shorter = earlier)", style = MaterialTheme.typography.bodyMedium)
                    Slider(value = eyeDelay.toFloat(), onValueChange = {
                        eyeDelay = it.roundToInt()
                        preferences.edit().putInt("eye_delay_seconds", eyeDelay).apply()
                    }, enabled = enabled, valueRange = 1f..4f, steps = 2)
                    Text("Saved automatically. Supplemental warnings work while recording a moving drive with the Drive Buddy map active; native Comma monitoring is unchanged. The signals can miss fatigue; stop safely if sleepy.", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Text("Read-only Comma signals; model polled up to four times per second while monitoring, latest 30 samples. Numeric model values are rounded only for display. Historical samples are timestamped, not current status.",
                        style = MaterialTheme.typography.bodySmall)
                    driverStreams.forEach { stream ->
                        Text("$stream: ${statuses[stream] ?: "Unavailable"}", style = MaterialTheme.typography.labelMedium)
                        latest[stream]?.let { sample ->
                            Text(driverTime.format(Instant.ofEpochMilli(sample.capturedAtMs)) + "\n" +
                                sample.fields.entries.joinToString("\n") { (field, value) ->
                                    "$field = " + if (stream == "driverStateV2") formatDriverValue(field, value) else value
                                },
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider()
                    Text("Recent samples (Toronto time)", style = MaterialTheme.typography.labelMedium)
                    if (history.isEmpty()) Text("No live samples received.")
                    history.asReversed().forEach { entry ->
                        Text(driverTime.format(Instant.ofEpochMilli(entry.sample.capturedAtMs)) + "  " + entry.stream +
                            "\n" + entry.sample.fields.entries.joinToString("  ") { (field, value) ->
                                "$field=" + if (entry.stream == "driverStateV2") formatDriverValue(field, value) else value
                            },
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } })
    }
}
