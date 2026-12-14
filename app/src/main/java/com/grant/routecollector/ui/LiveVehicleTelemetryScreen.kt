package com.grant.routecollector.ui

import android.os.SystemClock
import com.grant.routecollector.data.TrackingState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.grant.routecollector.integration.BlindspotSignal
import com.grant.routecollector.integration.DriveBuddyShadowClient
import com.grant.routecollector.integration.ReceiverBackoff
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val POLL_INTERVAL_MS = 500L
private const val LOG_LIMIT = 120

@Composable
internal fun LiveVehicleTelemetryScreen(endpoint: String, token: String, onClose: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val gpsSample by TrackingState.gpsSpeedDiagnostic.collectAsState()
    val configured = (endpoint.startsWith("https://") || endpoint.startsWith("http://")) &&
        endpoint.endsWith("/v1/advisory") && token.length >= 16
    var paused by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("") }
    var status by remember(endpoint, token) { mutableStateOf("Connecting…") }
    var entries by remember(endpoint, token) {
        mutableStateOf<List<DriveBuddyShadowClient.TelemetrySnapshot>>(emptyList())
    }
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }
    val aux = remember(endpoint, token) { mutableStateMapOf<String, DriveBuddyShadowClient.TelemetrySnapshot>() }
    val auxStatus = remember(endpoint, token) { mutableStateMapOf<String, String>() }
    val auxStreams = listOf("radarState", "driverMonitoringState", "selfdriveState", "longitudinalPlan")
    auxStreams.forEach { stream ->
        key(stream) {
            LaunchedEffect(endpoint, token, paused, lifecycle) {
                if (!configured || paused) return@LaunchedEffect
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    val client = DriveBuddyShadowClient(endpoint, token)
                    val backoff = ReceiverBackoff(1000L)
                    try {
                        while (true) {
                            var connected = false
                            try {
                                val sample = withContext(Dispatchers.IO) { client.readAuxTelemetry(stream) }
                                connected = true
                                if (sample != null && sample.isFresh(System.currentTimeMillis())) {
                                    aux[stream] = sample
                                    auxStatus[stream] = "Live"
                                } else {
                                    aux.remove(stream)
                                    auxStatus[stream] = "Unavailable or stale"
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                aux.remove(stream)
                                auxStatus[stream] = if (e.message == "HTTP 404") "Unsupported receiver" else "Unavailable"
                            }
                            delay(backoff.nextDelay(connected))
                        }
                    } finally {
                        aux.remove(stream)
                        auxStatus.remove(stream)
                    }
                }
            }
        }
    }

    LaunchedEffect(endpoint, token, paused, lifecycle) {
        if (!configured || paused) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val client = DriveBuddyShadowClient(endpoint, token)
            val backoff = ReceiverBackoff(POLL_INTERVAL_MS)
            status = "Connecting…"
            while (true) {
                val started = SystemClock.elapsedRealtime()
                var connected = false
                try {
                    val snapshot = withContext(Dispatchers.IO) { client.readTelemetry() }
                    status = when {
                        snapshot == null -> "Unavailable — receiver has no telemetry"
                        !snapshot.isFresh(System.currentTimeMillis()) -> {
                            connected = true
                            "Stale — receiver timestamp is outside the freshness window"
                        }
                        else -> {
                            connected = true
                            if (entries.firstOrNull() != snapshot) {
                                entries = (listOf(snapshot) + entries).take(LOG_LIMIT)
                            }
                            "Live"
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) }
                    status = when (reason) {
                        "HTTP 404", "HTTP 501" -> "Unavailable — receiver does not support telemetry ($reason)"
                        null -> "Unavailable — ${e.javaClass.simpleName}"
                        else -> "Unavailable — $reason"
                    }
                }
                val interval = backoff.nextDelay(connected)
                delay(if (connected) (interval - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0L) else interval)
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Live Vehicle Telemetry", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onClose) { Text("Close") }
            }
            Text(
                when {
                    !configured -> "Unavailable — enter the receiver URL and token in Settings"
                    paused -> "Paused"
                    else -> status
                }
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    label = { Text("Filter log") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { paused = !paused }, enabled = configured) {
                    Text(if (paused) "Resume" else "Pause")
                }
            }
            Text("Toyota blind-spot radar", style = MaterialTheme.typography.labelLarge)
            val indicators = liveBlindspotIndicators(
                entries.firstOrNull()?.toyotaBsm?.takeIf { !paused && status == "Live" }
            )
            for (signal in BlindspotSignal.entries) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(signal.label, style = MaterialTheme.typography.bodySmall)
                    Text(indicators[signal].label, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("Read-only telemetry log", style = MaterialTheme.typography.labelLarge)
            val query = filter.trim()
            val lines = entries.mapNotNull { snapshot ->
                val readings = snapshot.fields.entries
                    .map { (name, value) -> "$name: $value" }
                    .filter { it.contains(query, ignoreCase = true) }
                if (readings.isEmpty()) null else snapshot.capturedAtMs to readings
            }
            if (lines.isEmpty()) {
                Text(if (entries.isEmpty()) "No telemetry received yet" else "No matching signals")
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    val sample = entries.firstOrNull()?.takeIf { status == "Live" && !paused }
                    Text("Speed comparison", style = MaterialTheme.typography.labelLarge)
                    val gpsKph = gpsSample?.takeIf { !paused && SystemClock.elapsedRealtime() - it.second in 0L..2500L }?.first
                    Text("Phone GPS speed: ${gpsKph?.let { "%.1f km/h".format(Locale.CANADA, it) } ?: "Unavailable (recording required)"}", style = MaterialTheme.typography.bodySmall)
                    Text("Toyota CAN speed is experimental; dashboard match not yet verified.", style = MaterialTheme.typography.bodySmall)
                    telemetryPilotSignals.filter { it.third == "km/h" }.forEach { (field, label, _) ->
                        val raw = sample?.fields?.get(field)?.toDoubleOrNull()?.takeIf { it.isFinite() }
                        val kph = raw?.let { if (field in setOf("vCruise", "vCruiseCluster", "toyotaCanSpeedKph")) it else it * 3.6 }
                        Text("$label: ${kph?.let { "%.1f km/h".format(Locale.CANADA, it) } ?: "Unavailable"}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                items(auxStreams) { stream ->
                    Column {
                        Text("$stream: ${if (paused) "Paused" else auxStatus[stream] ?: "Connecting"}", style = MaterialTheme.typography.labelLarge)
                        if (!paused) aux[stream]?.fields?.forEach { (field, raw) ->
                            val value = when {
                                field.endsWith(".dRel") -> raw.toDoubleOrNull()?.let { "%.1f m".format(Locale.CANADA, it) } ?: raw
                                field.endsWith(".vRel") || field.endsWith(".vLead") -> raw.toDoubleOrNull()?.let { "%.1f km/h".format(Locale.CANADA, it * 3.6) } ?: raw
                                else -> raw
                            }
                            Text("$field: $value", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                items(lines) { (timestamp, readings) ->
                    Column {
                        Text(timeFormat.format(Date(timestamp)), style = MaterialTheme.typography.labelMedium)
                        Text(readings.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
