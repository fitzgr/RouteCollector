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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.grant.routecollector.integration.BlindspotIndicators
import com.grant.routecollector.integration.BlindspotReading
import com.grant.routecollector.integration.BlindspotSignal
import kotlinx.coroutines.delay

private val leftSignals = listOf(
    BlindspotSignal.LEFT_ADJACENT,
    BlindspotSignal.LEFT_BLINDSPOT,
    BlindspotSignal.LEFT_APPROACHING
)
private val rightSignals = listOf(
    BlindspotSignal.RIGHT_ADJACENT,
    BlindspotSignal.RIGHT_BLINDSPOT,
    BlindspotSignal.RIGHT_APPROACHING
)

// Same six live readings as the detection overlay. Keep the physical left/right
// sides fixed; blue indicates telemetry, not confirmation that a lane is clear.
@Composable
internal fun CompactRadarStatus(indicators: BlindspotIndicators) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier.width(14.dp).height(22.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for (signals in listOf(leftSignals, rightSignals)) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    for (signal in signals) {
                        val reading = indicators[signal]
                        val color = when (reading) {
                            BlindspotReading.DETECTED -> Color(0xFFD32F2F)
                            BlindspotReading.MONITORING -> Color(0xFF4F83CC)
                            BlindspotReading.UNAVAILABLE -> Color(0xFF777777)
                        }
                        Box(
                            Modifier.weight(1f).fillMaxWidth()
                                .background(color, RoundedCornerShape(1.dp))
                                .semantics { contentDescription = "${signal.label}, ${reading.label}" }
                        )
                    }
                }
            }
        }
    }
}

internal fun radarWarningVisible(indicators: BlindspotIndicators, nowMs: Long, dismissedUntilMs: Long): Boolean =
    nowMs >= dismissedUntilMs && BlindspotSignal.entries.any { indicators[it] == BlindspotReading.DETECTED }

@Composable
internal fun BoxScope.CompactRadarCar(indicators: BlindspotIndicators) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var dismissedUntil by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(100L)
        }
    }
    if (!radarWarningVisible(indicators, now, dismissedUntil)) return

    Dialog(
        onDismissRequest = { dismissedUntil = SystemClock.elapsedRealtime() + 10_000L },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().clickable {
                dismissedUntil = SystemClock.elapsedRealtime() + 10_000L
            },
            color = MaterialTheme.colorScheme.surface,
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(16.dp)) {
                val carWidth = maxWidth * 0.30f
                val carHeight = maxHeight * 0.72f
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadarZones(indicators, leftSignals, Modifier.weight(1f).fillMaxHeight(0.72f))
                    Box(
                        Modifier.width(carWidth).height(carHeight)
                            .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(32.dp))
                            .border(4.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(32.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("FRONT ↑", fontSize = 20.sp, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    RadarZones(indicators, rightSignals, Modifier.weight(1f).fillMaxHeight(0.72f))
                }
            }
        }
    }
}

@Composable
private fun RadarZones(
    indicators: BlindspotIndicators,
    signals: List<BlindspotSignal>,
    modifier: Modifier = Modifier
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        signals.forEachIndexed { index, signal ->
            val reading = indicators[signal]
            val color = when (reading) {
                BlindspotReading.DETECTED -> Color(0xFFD32F2F)
                BlindspotReading.MONITORING -> Color(0xFF4F83CC)
                BlindspotReading.UNAVAILABLE -> MaterialTheme.colorScheme.surfaceVariant
            }
            Box(
                Modifier.fillMaxWidth().weight(1f)
                    .background(color, RoundedCornerShape(12.dp))
                    .border(2.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (reading == BlindspotReading.UNAVAILABLE) "?" else
                        when (index) { 0 -> "ADJACENT"; 1 -> "BLIND"; else -> "APPROACHING" },
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = if (reading == BlindspotReading.UNAVAILABLE)
                        MaterialTheme.colorScheme.onSurfaceVariant else Color.White
                )
            }
        }
    }
}
