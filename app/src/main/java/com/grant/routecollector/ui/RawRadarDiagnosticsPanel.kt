package com.grant.routecollector.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.grant.routecollector.integration.RawRadarDiagnostics
import com.grant.routecollector.integration.RadarDisplayFrame
import com.grant.routecollector.integration.BlindspotSignal
import com.grant.routecollector.integration.RadarDiagnosticJournal
import androidx.compose.ui.platform.LocalContext
import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Recalculate freshness on every incoming sample and on a shared expiry clock. */
@Composable
internal fun liveRadarDisplayFrame(sample: RawRadarDiagnostics?): RadarDisplayFrame {
    val clock = produceState(System.currentTimeMillis(), sample != null) {
        value = System.currentTimeMillis()
        if (sample != null) {
            while (true) {
                delay(250)
                value = System.currentTimeMillis()
            }
        }
    }
    return remember(sample, clock) {
        derivedStateOf { sample?.displayFrame(clock.value) ?: RadarDisplayFrame() }
    }.value
}

/** Temporary debug panel using the same immutable display frame as the bars. */
@Composable
internal fun RawRadarDiagnosticsPanel(frame: RadarDisplayFrame, journal: RadarDiagnosticJournal, telemetryStatus: String) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(500)
            value = System.currentTimeMillis()
        }
    }
    val formatter = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }
    val time = frame.radarTimestamp?.let { formatter.format(Date(it)) } ?: "?"
    val active = frame.detectionActive?.toString() ?: "?"
    val style = MaterialTheme.typography.labelSmall
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Raw radar (test)", style = style)
            Text("Radar: $time", style = style)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("", Modifier.weight(0.7f), style = style)
            listOf("Adjacent", "Blind spot", "Approaching").forEach {
                Text(it, Modifier.weight(1f), style = style, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
        for ((label, prefix) in listOf("Left" to "left", "Right" to "right")) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(0.7f), style = style)
                for (suffix in listOf("Adjacent", "Blindspot", "Approaching")) {
                    val signal = BlindspotSignal.entries.first { it.field == prefix + suffix }
                    val reading = frame[signal]
                    Text(
                        reading?.toString() ?: "?",
                        Modifier.weight(1f),
                        color = if (reading == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = style, textAlign = TextAlign.Center,
                    )
                }
            }
        }
        Text("Detection active: $active · false ≠ safe lane", style = style)
        Text("Age: ${journal.radarAge(now)} · Last response: ${journal.responseAge(SystemClock.elapsedRealtime())}", style = style)
        Text(journal.lastOutcome, style = style)
        TextButton(
            onClick = {
                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Drive Buddy radar diagnostics",
                    journal.report(System.currentTimeMillis(), SystemClock.elapsedRealtime(), telemetryStatus)))
                copied = true
            },
            contentPadding = PaddingValues(0.dp),
        ) { Text(if (copied) "Copy radar diagnostics again" else "Copy radar diagnostics", style = style) }
    }
}
