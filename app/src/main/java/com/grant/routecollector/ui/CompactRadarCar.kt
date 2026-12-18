package com.grant.routecollector.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.grant.routecollector.integration.BlindspotIndicators
import com.grant.routecollector.integration.BlindspotReading
import com.grant.routecollector.integration.BlindspotSignal
import kotlinx.coroutines.delay

private val radarSignals = listOf(
    BlindspotSignal.LEFT_ADJACENT, BlindspotSignal.LEFT_BLINDSPOT, BlindspotSignal.LEFT_APPROACHING,
    BlindspotSignal.RIGHT_ADJACENT, BlindspotSignal.RIGHT_BLINDSPOT, BlindspotSignal.RIGHT_APPROACHING,
)

@Composable
internal fun BoxScope.CompactRadarCar(indicators: BlindspotIndicators) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var dismissedUntil by remember { mutableLongStateOf(0L) }
    val startedAt = remember { SystemClock.elapsedRealtime() }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(100L)
        }
    }
    val anyRed = radarSignals.any { indicators[it] == BlindspotReading.DETECTED }
    val periodicFlash = (now - startedAt) % 60_000L < 1_000L
    val visible = now >= dismissedUntil && (anyRed || periodicFlash)
    if (!visible) return

    Surface(
        modifier = Modifier.align(Alignment.Center).clickable {
            dismissedUntil = SystemClock.elapsedRealtime() + 10_000L
        },
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 5.dp,
        shadowElevation = 5.dp,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
    ) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RadarZones(indicators, true)
                Box(
                    Modifier.width(48.dp).height(110.dp)
                        .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(14.dp))
                        .border(2.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) { Text("▲", color = MaterialTheme.colorScheme.onSecondaryContainer) }
                RadarZones(indicators, false)
            }
        }
    }
}

@Composable
private fun RadarZones(indicators: BlindspotIndicators, left: Boolean) {
    val signals = if (left) radarSignals.take(3) else radarSignals.takeLast(3)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        signals.forEach { signal ->
            val reading = indicators[signal]
            val color = when (reading) {
                BlindspotReading.DETECTED -> Color(0xFFD32F2F)
                BlindspotReading.MONITORING -> Color(0xFF4F83CC)
                BlindspotReading.UNAVAILABLE -> MaterialTheme.colorScheme.surfaceVariant
            }
            Box(
                Modifier.width(22.dp).height(30.dp)
                    .background(color, RoundedCornerShape(4.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (reading == BlindspotReading.UNAVAILABLE) Text("?", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
