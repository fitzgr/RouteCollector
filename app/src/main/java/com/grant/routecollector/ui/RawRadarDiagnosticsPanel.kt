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
internal fun RawRadarDiagnosticsPanel(frame: RadarDisplayFrame) {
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
        Text("Detection active: $active · red=true · blue=false (not lane clear) · ?=unavailable", style = style)
    }
}
