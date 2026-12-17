package com.grant.routecollector.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.grant.routecollector.integration.RawRadarDiagnostics
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Temporary debug panel; consumes the exact same carState snapshot as the four bars. */
@Composable
internal fun RawRadarDiagnosticsPanel(sample: RawRadarDiagnostics?) {
    val now by produceState(System.currentTimeMillis(), sample) {
        value = System.currentTimeMillis()
        // Expire a displayed sample even if an HTTP request is still in flight.
        if (sample != null) {
            while (true) {
                delay(250)
                value = System.currentTimeMillis()
            }
        }
    }
    val formatter = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }
    val time = sample?.freshRadarTimestamp(now)?.let { formatter.format(Date(it)) } ?: "?"
    val active = sample?.value("bsmDetectionActive", now)?.toString() ?: "?"
    val style = MaterialTheme.typography.labelSmall
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Raw radar (test)", style = style)
            Text("Radar: $time", style = style)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("", Modifier.weight(0.7f), style = style)
            listOf("Adjacent", "Approaching", "Blind spot").forEach {
                Text(it, Modifier.weight(1f), style = style, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
        for ((label, prefix) in listOf("Left" to "left", "Right" to "right")) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(0.7f), style = style)
                for (suffix in listOf("Adjacent", "Approaching", "Blindspot")) {
                    val reading = sample?.value(prefix + suffix, now)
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
    }
}
