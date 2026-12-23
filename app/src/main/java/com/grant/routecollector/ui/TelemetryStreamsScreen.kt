package com.grant.routecollector.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.grant.routecollector.integration.DriveBuddyShadowClient
import com.grant.routecollector.integration.DriveBuddyShadowClient.TelemetrySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val blindspotTelemetryFields = linkedMapOf(
    "leftBlindspot" to "Left blind spot (combined)",
    "rightBlindspot" to "Right blind spot (combined)",
    "leftAdjacent" to "Left adjacent",
    "leftApproaching" to "Left approaching",
    "rightAdjacent" to "Right adjacent",
    "rightApproaching" to "Right approaching",
    "bsmAdjacentEnabled" to "Adjacent detection enabled",
    "bsmApproachingEnabled" to "Approaching detection enabled",
)

internal fun blindspotTelemetryValue(fields: Map<String, String>, field: String): String {
    val enableField = when (field) {
        "leftAdjacent", "rightAdjacent" -> "bsmAdjacentEnabled"
        "leftApproaching", "rightApproaching" -> "bsmApproachingEnabled"
        else -> null
    }
    if (enableField != null && fields[enableField] != "true") return "Unavailable"
    return when (fields[field]) {
        "true" -> if (field.startsWith("bsm")) "Enabled" else "Detected (true)"
        "false" -> if (field.startsWith("bsm")) "Disabled" else "Not detected (false)"
        else -> "Unavailable"
    }
}

internal val telemetryPilotSignals = listOf(
    Triple("vEgo", "Vehicle speed (wheel estimate)", "km/h"),
    Triple("vEgoCluster", "Comma display speed (estimate)", "km/h"),
    Triple("toyotaCanSpeedKph", "Toyota CAN vehicle speed (diagnostic)", "km/h"),
    Triple("cruiseState.speed", "Toyota cruise set speed", "km/h"),
    Triple("cruiseState.speedCluster", "Toyota displayed cruise set speed", "km/h"),
    Triple("vCruise", "openpilot cruise set speed", "km/h"),
    Triple("vCruiseCluster", "openpilot displayed cruise set speed", "km/h"),
    Triple("aEgo", "Acceleration", "m/s²"),
    Triple("steeringAngleDeg", "Steering angle", "°"),
)

internal data class TelemetryConsole(
    val latest: TelemetrySnapshot? = null,
    val events: List<TelemetrySnapshot> = emptyList(),
) {
    fun receive(snapshot: TelemetrySnapshot): TelemetryConsole =
        copy(latest = snapshot, events = if (events.lastOrNull() == snapshot) events
        else (events + snapshot).takeLast(120))

    fun renderedEvents(modelValues: Boolean = false): List<String> {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS z", Locale.CANADA)
        return events.asReversed().map { snapshot ->
            val time = format.format(Date(snapshot.capturedAtMs))
            "$time  " + snapshot.fields.entries.joinToString("  ") { (key, value) -> "$key=" + if (modelValues) formatDriverValue(key, value) else value }
        }
    }
}

@Composable
internal fun TelemetryStreamsScreen(endpoint: String, token: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val preferences = remember(context) {
        context.getSharedPreferences("telemetry_stream_display", Context.MODE_PRIVATE)
    }
    var enabled by remember(preferences) {
        mutableStateOf(preferences.getStringSet("enabled_streams", setOf("carState")).orEmpty().toSet())
    }
    val configured = (endpoint.startsWith("http://") || endpoint.startsWith("https://")) &&
        endpoint.endsWith("/v1/advisory") && token.length >= 16
    val consoles = remember(endpoint, token) { mutableStateMapOf<String, TelemetryConsole>() }
    val statuses = remember(endpoint, token) { mutableStateMapOf<String, String>() }
    val catalogue = TelemetryStreamCatalogue
    var stream by rememberSaveable { mutableStateOf(catalogue.mainStreams.first()) }
    var showMore by remember { mutableStateOf(false) }

    catalogue.liveStreams.forEach { name ->
        key(name) {
            val active = configured && name in enabled
            LaunchedEffect(endpoint, token, lifecycle, active) {
                if (!active) return@LaunchedEffect
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    val client = DriveBuddyShadowClient(endpoint, token)
                    statuses[name] = "Connecting…"
                    try {
                        while (true) {
                            val started = SystemClock.elapsedRealtime()
                            try {
                                val snapshot = withContext(Dispatchers.IO) {
                                    if (name == "carState") {
                                        client.readTelemetry()?.let { sample ->
                                            sample.copy(fields = telemetryPilotSignals.mapNotNull { (field) ->
                                                sample.fields[field]?.takeIf { it.toDoubleOrNull()?.isFinite() == true }
                                                    ?.let { field to it }
                                            }.toMap() + sample.fields.filter { (key, value) ->
                                                (key in blindspotTelemetryFields || key in setOf("cruiseState.enabled", "cruiseState.available")) && (value == "true" || value == "false")
                                            })
                                        }
                                    } else if (name == "controlsState") client.readControlsTelemetry() else client.readAuxTelemetry(name)
                                }
                                val console = consoles[name] ?: TelemetryConsole()
                                statuses[name] = when {
                                    snapshot == null -> "Unavailable — no vehicle samples"
                                    !snapshot.isFresh(System.currentTimeMillis()) -> "Stale"
                                    snapshot.fields.isEmpty() -> "Unavailable — no matching signals"
                                    else -> "Live"
                                }
                                consoles[name] = if (statuses[name] == "Live" && snapshot != null) {
                                    console.receive(snapshot)
                                } else console.copy(latest = null)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statuses[name] = if (e.message == "HTTP 404" && name != "carState") {
                                    "Unsupported by this receiver"
                                } else {
                                    val reason = e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) }
                                        ?: e.javaClass.simpleName
                                    "Disconnected — $reason"
                                }
                                consoles[name]?.let { consoles[name] = it.copy(latest = null) }
                            }
                            val interval = if (statuses[name] == "Unsupported by this receiver") 5_000L else 500L
                            delay((interval - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(100L))
                        }
                    } finally {
                        consoles[name]?.let { consoles[name] = it.copy(latest = null) }
                        statuses.remove(name)
                    }
                }
            }
        }
    }

    val mainTab = catalogue.mainStreams.indexOf(stream)
    val supported = stream in catalogue.liveStreams
    val active = stream in enabled
    val console = consoles[stream]
    val events = remember(console?.events, stream) { console?.renderedEvents(stream == "driverStateV2").orEmpty() }
    val fields = catalogue.fieldsFor(stream)

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Telemetry Streams", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onClose) { Text("Close") }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ScrollableTabRow(
                    selectedTabIndex = mainTab.coerceAtLeast(0),
                    modifier = Modifier.weight(1f),
                    edgePadding = 0.dp,
                    indicator = { positions ->
                        if (mainTab >= 0) {
                            with(TabRowDefaults) {
                                SecondaryIndicator(Modifier.tabIndicatorOffset(positions[mainTab]))
                            }
                        }
                    },
                ) {
                    catalogue.mainStreams.forEach { name ->
                        Tab(selected = stream == name, onClick = { stream = name }, text = { Text(name) })
                    }
                }
                Box {
                    TextButton(onClick = { showMore = true }) { Text("More") }
                    DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                        catalogue.moreStreams.forEach { name ->
                            DropdownMenuItem(text = { Text(name) }, onClick = {
                                stream = name
                                showMore = false
                            })
                        }
                    }
                }
            }
            key(stream) {
                var showFields by rememberSaveable { mutableStateOf(false) }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        Text(stream, style = MaterialTheme.typography.headlineSmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Enable stream", Modifier.weight(1f))
                            Switch(checked = active, onCheckedChange = { checked ->
                                enabled = if (checked) enabled + stream else enabled - stream
                                preferences.edit().putStringSet("enabled_streams", enabled).apply()
                            })
                        }
                        Text(when {
                            !supported -> "Unsupported — this stream has no Drive Buddy bridge mapping"
                            !active -> "Disabled"
                            !configured -> "Disconnected — configure receiver URL and token"
                            else -> statuses[stream] ?: "Connecting…"
                        })
                        Text("Read-only · shadow only", style = MaterialTheme.typography.bodySmall)
                    }
                    if (stream == "carState") {
                        items(telemetryPilotSignals) { (field, label, unit) ->
                            val raw = console?.latest?.fields?.get(field)?.toDoubleOrNull().takeIf { active }
                            val value = when {
                                raw == null -> "Unavailable"
                                field in setOf("vEgo", "vEgoCluster", "cruiseState.speed", "cruiseState.speedCluster") -> "%.1f %s".format(Locale.CANADA, raw * 3.6, unit)
                                else -> "%.2f %s".format(Locale.CANADA, raw, unit)
                            }
                            Text("$label ($field)", style = MaterialTheme.typography.labelLarge)
                            Text(value, style = MaterialTheme.typography.bodyLarge)
                        }
                        items(blindspotTelemetryFields.entries.toList()) { (field, label) ->
                            Text(label, style = MaterialTheme.typography.labelLarge)
                            Text(blindspotTelemetryValue(if (active) console?.latest?.fields.orEmpty() else emptyMap(), field),
                                style = MaterialTheme.typography.bodyLarge)
                        }
                        if (active) console?.latest?.let { latest ->
                            item {
                                val time = DateFormat.getTimeInstance().format(Date(latest.capturedAtMs))
                                Text("Sample: $time", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (stream != "carState" && supported) {
                        items(console?.latest?.fields?.entries?.toList().orEmpty()) { (field, raw) ->
                            val value = when {
                                stream == "driverStateV2" -> formatDriverValue(field, raw)
                                field.endsWith(".dRel") -> raw.toDoubleOrNull()?.let { "%.1f m".format(Locale.CANADA, it) } ?: raw
                                field.endsWith(".vRel") || field.endsWith(".vLead") -> raw.toDoubleOrNull()?.let { "%.1f km/h".format(Locale.CANADA, it * 3.6) } ?: raw
                                else -> raw
                            }
                            Text(field, style = MaterialTheme.typography.labelLarge)
                            Text(value, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    if (fields.isNotEmpty()) {
                        item {
                            TextButton(onClick = { showFields = !showFields }) {
                                Text(if (showFields) "Hide field catalogue" else "Show field catalogue")
                            }
                            if (showFields) {
                                Text("${catalogue.schemaVersion} catalogue · availability shown above")
                                Text(fields.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    item {
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Incoming console", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            TextButton(enabled = events.isNotEmpty(), onClick = {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                clipboard.setPrimaryClip(ClipData.newPlainText(stream, events.joinToString("\n")))
                            }) { Text("Copy console") }
                        }
                        if (events.isEmpty()) Text("No samples received")
                    }
                    items(events) { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}
