package com.grant.routecollector.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.grant.routecollector.integration.DriveBuddyShadowClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Small, opt-in read-only carState pilot. Does not change the existing
 * LiveVehicleTelemetryScreen or subscribe to additional Comma streams.
 */
@Composable
internal fun TelemetryStreamsPilotScreen(endpoint: String, token: String, onClose: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val configured = (endpoint.startsWith("http://") || endpoint.startsWith("https://")) &&
        endpoint.endsWith("/v1/advisory") && token.length >= 16
    var status by remember(endpoint, token) { mutableStateOf("Connecting…") }
    var fields by remember(endpoint, token) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var capturedAtMs by remember(endpoint, token) { mutableLongStateOf(0L) }

    LaunchedEffect(endpoint, token, lifecycle) {
        if (!configured) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val client = DriveBuddyShadowClient(endpoint, token)
            while (true) {
                val started = SystemClock.elapsedRealtime()
                try {
                    val snapshot = withContext(Dispatchers.IO) { client.readTelemetry() }
                    if (snapshot == null) {
                        status = "Unavailable — no vehicle samples"
                        fields = emptyMap()
                    } else if (!snapshot.isFresh(System.currentTimeMillis())) {
                        status = "Stale"
                        fields = emptyMap()
                    } else {
                        status = "Live"
                        capturedAtMs = snapshot.capturedAtMs
                        fields = snapshot.fields
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status = "Disconnected — " + (e.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) } ?: e.javaClass.simpleName)
                    fields = emptyMap()
                }
                delay((500L - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(100L))
            }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Telemetry Streams", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Text("carState · read-only pilot", style = MaterialTheme.typography.titleMedium)
                Text(if (configured) status else "Disconnected — configure receiver URL and token")
                Text("Three signals only · no additional Comma subscriptions", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                val signals = listOf(
                    Triple("vEgo", "Vehicle speed", "km/h"),
                    Triple("aEgo", "Acceleration", "m/s²"),
                    Triple("steeringAngleDeg", "Steering angle", "°"),
                )
                signals.forEach { (key, label, unit) ->
                    val raw = fields[key]?.toDoubleOrNull()
                    val value = if (raw == null) "Unavailable" else when (key) {
                        "vEgo" -> "%.1f %s".format(java.util.Locale.CANADA, raw * 3.6, unit)
                        else -> "%.2f %s".format(java.util.Locale.CANADA, raw, unit)
                    }
                    Column {
                        Text("$label ($key)", style = MaterialTheme.typography.labelLarge)
                        Text(value, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (capturedAtMs > 0L && status == "Live") {
                    Text("Sample: " + java.text.DateFormat.getTimeInstance().format(java.util.Date(capturedAtMs)),
                        style = MaterialTheme.typography.bodySmall)
                }
                Text("Other openpilot streams are not enabled in this pilot.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
