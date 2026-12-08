package com.grant.routecollector.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.grant.routecollector.integration.DriveBuddyShadowClient
import com.grant.routecollector.integration.SignSuggestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun CruisePreviewControls(endpoint: String, token: String, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember(endpoint, token) { mutableStateOf("") }

    Text("Cruise adjustment preview (display only)")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(1 to "+1 km/h", -1 to "-1 km/h").forEach { (delta, label) ->
            OutlinedButton(enabled = enabled && !busy, onClick = {
                busy = true
                status = "Sending $label..."
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { DriveBuddyShadowClient(endpoint, token).sendCruisePreview(delta) }
                        status = "Comma acknowledged $label (display only)"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = when (e.message) {
                            "HTTP 401" -> "Comma rejected the token"
                            "HTTP 404", "HTTP 501" -> "Comma bridge does not support cruise previews"
                            "HTTP 400" -> "Comma rejected the request. Check the device clocks."
                            "Invalid display-only acknowledgement" -> "Comma returned an invalid acknowledgement"
                            else -> "Preview failed (${e.message?.takeIf { it.startsWith("HTTP ") } ?: e.javaClass.simpleName})"
                        }
                    } finally {
                        busy = false
                    }
                }
            }) { Text(label) }
        }
    }
    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun CameraSignReview(
    sign: SignSuggestion,
    isStopped: () -> Boolean,
    save: suspend (Int, Boolean) -> Unit,
    dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var correcting by remember(sign.id) { mutableStateOf(false) }
    var speed by remember(sign.id) { mutableStateOf(sign.speedKph.toString()) }
    var advance by remember(sign.id) { mutableStateOf(sign.kind == "advance") }
    var saving by remember(sign.id) { mutableStateOf(false) }
    var error by remember(sign.id) { mutableStateOf(false) }
    val saveSign: (Int, Boolean) -> Unit = { kph, isAdvance ->
        if (isStopped() && !saving) {
            saving = true
            scope.launch {
                try {
                    save(kph, isAdvance)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    error = true
                } finally {
                    saving = false
                }
            }
        }
    }

    Text(
        "Camera suggestion  ${sign.speedKph} km/h  ${if (sign.kind == "advance") "Advance sign" else "Zone begins"}" +
            "  ${(sign.confidence * 100).roundToInt()}%",
        style = MaterialTheme.typography.bodySmall,
    )
    Row {
        TextButton(enabled = !saving, onClick = { saveSign(sign.speedKph, sign.kind == "advance") }) { Text("Confirm") }
        TextButton(enabled = !saving, onClick = { if (isStopped()) correcting = true }) { Text("Correct") }
        TextButton(enabled = !saving, onClick = { if (isStopped()) dismiss() }) { Text("Dismiss") }
    }
    if (error) Text("Could not save the sign. Try again.", color = MaterialTheme.colorScheme.error)

    if (correcting) {
        val correctedSpeed = speed.toIntOrNull()?.takeIf { it in 20..130 }
        AlertDialog(
            onDismissRequest = { if (!saving) correcting = false },
            title = { Text("Correct speed sign") },
            text = {
                Column {
                    OutlinedTextField(
                        value = speed,
                        onValueChange = { speed = it.filter(Char::isDigit).take(3) },
                        label = { Text("Speed (20–130 km/h)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = !advance, onClick = { advance = false }, label = { Text("Zone begins") })
                        FilterChip(selected = advance, onClick = { advance = true }, label = { Text("Advance sign") })
                    }
                    if (error) Text("Could not save the sign. Try again.", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = correctedSpeed != null && !saving, onClick = {
                    correctedSpeed?.let { saveSign(it, advance) }
                }) { Text("Save correction") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { correcting = false }) { Text("Cancel") } },
        )
    }
}
