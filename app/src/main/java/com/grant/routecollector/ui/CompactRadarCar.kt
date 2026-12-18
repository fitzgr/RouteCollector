package com.grant.routecollector.ui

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

@Composable
internal fun BoxScope.CompactRadarCar(indicators: BlindspotIndicators) {
    var expanded by remember { mutableStateOf(true) }
    Surface(
        modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 5.dp,
        shadowElevation = 3.dp,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
    ) {
        Column(Modifier.padding(7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if (expanded) "Radar  −" else "Radar  +",
                modifier = Modifier.clickable { expanded = !expanded }.padding(horizontal = 6.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelSmall,
            )
            if (expanded) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadarZones(indicators, true)
                    Box(
                        Modifier.width(37.dp).height(92.dp)
                            .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp))
                            .border(2.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) { Text("▲", color = MaterialTheme.colorScheme.onSecondaryContainer) }
                    RadarZones(indicators, false)
                }
            }
        }
    }
}

@Composable
private fun RadarZones(indicators: BlindspotIndicators, left: Boolean) {
    val signals = if (left) listOf(
        BlindspotSignal.LEFT_ADJACENT, BlindspotSignal.LEFT_BLINDSPOT, BlindspotSignal.LEFT_APPROACHING,
    ) else listOf(
        BlindspotSignal.RIGHT_ADJACENT, BlindspotSignal.RIGHT_BLINDSPOT, BlindspotSignal.RIGHT_APPROACHING,
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        signals.forEach { signal ->
            val reading = indicators[signal]
            val color = when (reading) {
                BlindspotReading.DETECTED -> Color(0xFFD32F2F)
                BlindspotReading.MONITORING -> Color(0xFF4F83CC)
                BlindspotReading.UNAVAILABLE -> MaterialTheme.colorScheme.surfaceVariant
            }
            Box(
                Modifier.width(17.dp).height(25.dp)
                    .background(color, RoundedCornerShape(4.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) { if (reading == BlindspotReading.UNAVAILABLE) Text("?", style = MaterialTheme.typography.labelSmall) }
        }
    }
}
