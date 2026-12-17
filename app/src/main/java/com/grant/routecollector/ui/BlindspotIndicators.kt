package com.grant.routecollector.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.grant.routecollector.integration.BlindspotIndicators
import com.grant.routecollector.integration.BlindspotReading
import com.grant.routecollector.integration.BlindspotSignal
import com.grant.routecollector.integration.ToyotaBsmSample
import kotlinx.coroutines.delay

@Composable
internal fun liveBlindspotIndicators(sample: ToyotaBsmSample?): BlindspotIndicators {
    val initial = remember(sample) { sample?.indicators(System.currentTimeMillis()) ?: BlindspotIndicators() }
    val current by key(sample) {
        produceState(initial) {
            if (sample != null) {
                // The combined carState flags and separate radar flags expire independently.
                val deadlines = listOfNotNull(
                    sample.carStateCapturedAtMs + ToyotaBsmSample.CAR_STATE_MAX_AGE_MS + 1,
                    sample.radarCapturedAtMs?.plus(ToyotaBsmSample.MAX_AGE_MS + 1),
                ).distinct().sorted()
                for (deadline in deadlines) {
                    delay((deadline - System.currentTimeMillis()).coerceAtLeast(0L))
                    value = sample.indicators(System.currentTimeMillis())
                }
            }
        }
    }
    return current
}

@Composable
internal fun BoxScope.BlindspotEdges(indicators: BlindspotIndicators) {
    // Physical vehicle sides stay fixed across layout directions.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.align(Alignment.CenterStart).fillMaxHeight().width(16.dp).padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BlindspotBar(BlindspotSignal.LEFT_ADJACENT, indicators, Modifier.weight(1f))
            BlindspotBar(BlindspotSignal.LEFT_BLINDSPOT, indicators, Modifier.weight(1f))
            BlindspotBar(BlindspotSignal.LEFT_APPROACHING, indicators, Modifier.weight(1f))
        }
        Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(16.dp).padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BlindspotBar(BlindspotSignal.RIGHT_ADJACENT, indicators, Modifier.weight(1f))
            BlindspotBar(BlindspotSignal.RIGHT_BLINDSPOT, indicators, Modifier.weight(1f))
            BlindspotBar(BlindspotSignal.RIGHT_APPROACHING, indicators, Modifier.weight(1f))
        }
    }
}

@Composable
private fun BlindspotBar(signal: BlindspotSignal, indicators: BlindspotIndicators, modifier: Modifier) {
    val reading = indicators[signal]
    val shape = RoundedCornerShape(4.dp)
    val color = when (reading) {
        BlindspotReading.DETECTED -> Color(0xFFD32F2F)
        BlindspotReading.MONITORING -> Color(0xFF4F83CC)
        BlindspotReading.UNAVAILABLE -> MaterialTheme.colorScheme.surface
    }
    val outline = if (reading == BlindspotReading.UNAVAILABLE) {
        Modifier.border(1.dp, MaterialTheme.colorScheme.outline, shape)
    } else Modifier
    Box(
        modifier.fillMaxWidth().background(color, shape).then(outline)
            .semantics { contentDescription = "${signal.label}, ${reading.label}" },
        contentAlignment = Alignment.Center,
    ) {
        if (reading == BlindspotReading.UNAVAILABLE) {
            Text("?", style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

@Composable
internal fun TestBlindspotIndicators(onClose: () -> Unit) {
    var selected by remember { mutableStateOf(emptySet<BlindspotSignal>()) }
    var unavailable by remember { mutableStateOf(false) }
    val indicators = if (unavailable) BlindspotIndicators() else BlindspotIndicators.test(selected)
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.safeDrawingPadding().fillMaxSize()) {
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp).verticalScroll(rememberScrollState())) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Test Indicators", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = onClose) { Text("Done") }
                    }
                    Text("Simulation · Top: adjacent. Middle: blind spot (combined). Bottom: approaching. Blue: monitoring data, not a clear-lane indication. Red: detected. ?: unavailable.")
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Simulate unavailable data", Modifier.weight(1f))
                        Switch(checked = unavailable, onCheckedChange = { unavailable = it })
                    }
                    for (signal in BlindspotSignal.entries) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(signal.label, Modifier.weight(1f))
                            Switch(
                                checked = signal in selected, enabled = !unavailable,
                                onCheckedChange = { selected = if (it) selected + signal else selected - signal },
                                modifier = Modifier.semantics { contentDescription = signal.label },
                            )
                        }
                    }
                }
                BlindspotEdges(indicators)
            }
        }
    }
}
