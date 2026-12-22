package com.grant.routecollector.ui

import android.os.SystemClock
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
    driverStreams.forEach { stream ->
        key(stream) {
            val subscribe = configured && (stream != "deviceState" || open)
            LaunchedEffect(endpoint, token, lifecycle, subscribe) {
                if (!subscribe) return@LaunchedEffect
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    val client = DriveBuddyShadowClient(endpoint, token)
                    val backoff = ReceiverBackoff(1000L)
                    try {
                        while (true) {
                            val start = SystemClock.elapsedRealtime()
                            var reached = false
                            try {
                                val sample = withContext(Dispatchers.IO) { client.readAuxTelemetry(stream) }
                                reached = true
                                val fresh = sample?.takeIf { it.isFresh(System.currentTimeMillis()) }
                                statuses[stream] = when {
                                    sample == null -> "No sample"
                                    fresh == null -> "Stale"
                                    else -> "Live"
                                }
                                if (fresh == null) latest.remove(stream) else {
                                    latest[stream] = fresh
                                    history = retainDriverSamples(history, DriverConsoleSample(stream, fresh))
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
            if (policy != null) Text(driverPolicySummary(policy), maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
        }
    }
    if (open) {
        AlertDialog(onDismissRequest = { open = false }, title = { Text("Driver monitoring - live") },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    Text("Saved automatically. Supplemental warnings only while recording a moving drive on this live screen; native Comma monitoring is unchanged. The signals can miss fatigue; stop safely if sleepy.", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Text("Read-only Comma signals; approximately one sample per second per stream, latest 30 samples. Model scores are not a diagnosis or an assurance of alertness. Historical samples are timestamped, not current status.",
                        style = MaterialTheme.typography.bodySmall)
                    driverStreams.forEach { stream ->
                        Text("$stream: ${statuses[stream] ?: "Unavailable"}", style = MaterialTheme.typography.labelMedium)
                        latest[stream]?.let { sample ->
                            Text(driverTime.format(Instant.ofEpochMilli(sample.capturedAtMs)) + "\n" +
                                sample.fields.entries.joinToString("\n") { (field, value) -> "$field = $value" },
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider()
                    Text("Recent samples (Toronto time)", style = MaterialTheme.typography.labelMedium)
                    if (history.isEmpty()) Text("No live samples received.")
                    history.asReversed().forEach { entry ->
                        Text(driverTime.format(Instant.ofEpochMilli(entry.sample.capturedAtMs)) + "  " + entry.stream +
                            "\n" + entry.sample.fields.entries.joinToString("  ") { (field, value) -> "$field=$value" },
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } })
    }
}
