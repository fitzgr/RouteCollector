package com.grant.routecollector.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grant.routecollector.integration.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val localTrafficTime = DateTimeFormatter.ofPattern("HH:mm:ss z", Locale.CANADA)
    .withZone(ZoneId.of("America/Toronto"))

/** Fixed-size read-only summary above the map. Detailed review is available when stopped. */
@Composable
internal fun TrafficApiConsole(drivingSession: Boolean, speedKph: Float?) {
    val context = LocalContext.current
    val state by TrafficApiDiagnostics.snapshot.collectAsStateWithLifecycle()
    val matchSummary by TrafficApiDiagnostics.lookAhead.collectAsStateWithLifecycle()
    val here = remember(context, drivingSession) { HereTraffic.config(context) }
    val hasHereKey by produceState<Boolean?>(null, context, drivingSession) {
        value = withContext(Dispatchers.IO) { HereTraffic.key(context).isNotBlank() }
    }
    val has511Key by produceState<Boolean?>(null, context, drivingSession) {
        value = withContext(Dispatchers.IO) { TrafficAlerts.vault.key(context).isNotBlank() }
    }
    val tomEnabled = remember(context, drivingSession) { TomTomTraffic.enabled(context) }
    val hasTomKey = remember(context, drivingSession) { TomTomTraffic.key(context).isNotBlank() }
    val canReview = !drivingSession || (speedKph != null && speedKph.isFinite() && speedKph <= 1f)
    var showDetails by remember { mutableStateOf(false) }
    LaunchedEffect(canReview) { if (!canReview) showDetails = false }

    fun configuredState(endpoint: TrafficApiEndpoint): String? = when (endpoint) {
        TrafficApiEndpoint.ON_EVENTS, TrafficApiEndpoint.ON_CONDITIONS, TrafficApiEndpoint.ON_ALERTS ->
            if (has511Key == false) "No key" else null
        TrafficApiEndpoint.HERE_FLOW, TrafficApiEndpoint.HERE_INCIDENTS ->
            when {
                !here.enabled || (endpoint == TrafficApiEndpoint.HERE_FLOW && !here.flow) ||
                    (endpoint == TrafficApiEndpoint.HERE_INCIDENTS && !here.incidents) -> "Off"
                hasHereKey == false -> "No key"
                else -> null
            }
        TrafficApiEndpoint.TOM_FLOW, TrafficApiEndpoint.TOM_INCIDENTS ->
            if (!tomEnabled) "Off" else if (!hasTomKey) "No key" else null
    }
    fun status(endpoint: TrafficApiEndpoint): String {
        val last = state.latest[endpoint]
        return configuredState(endpoint) ?: last?.status ?: if (drivingSession) "Waiting" else "Idle"
    }
    fun time(entry: TrafficApiEntry) = localTrafficTime.format(Instant.ofEpochMilli(entry.timeMillis))

    Surface(
        modifier = Modifier.fillMaxWidth().clickable(enabled = canReview, onClick = { showDetails = true }),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (drivingSession) "Traffic API · live" else "Traffic API · last checks",
                    style = MaterialTheme.typography.labelMedium)
                Text(if (canReview) "Tap for log" else state.recent.firstOrNull()?.let { time(it) }.orEmpty(),
                    style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
            TrafficApiEndpoint.values().groupBy { it.provider }.forEach { (provider, endpoints) ->
                Text("$provider  " + endpoints.joinToString(" · ") { "${it.label}: ${status(it)}" },
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (drivingSession) Text("Look ahead: $matchSummary", style = MaterialTheme.typography.labelSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    if (showDetails && canReview) {
        val log = state.recent.joinToString("\n\n") {
            "${time(it)}  ${it.endpoint.provider} ${it.endpoint.label}: ${it.status}\n${it.detail}"
        }.ifBlank { "No live checks yet. Start a drive with the providers enabled." }
        AlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text("Live traffic API diagnostics") },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Latest 30 checking, response and error messages (Toronto time). API success does not mean the road is clear.",
                        style = MaterialTheme.typography.bodySmall)
                    Text(log, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { showDetails = false }) { Text("Done") } },
            dismissButton = {
                TextButton(onClick = {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("Traffic API diagnostics", log))
                }) { Text("Copy") }
            }
        )
    }
}
