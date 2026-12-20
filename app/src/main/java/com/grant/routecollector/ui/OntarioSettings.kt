package com.grant.routecollector.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grant.routecollector.integration.TrafficAlerts
import kotlinx.coroutines.*

@Composable
internal fun OntarioSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    val status by TrafficAlerts.status.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        if (withContext(Dispatchers.IO) { TrafficAlerts.vault.key(context).isNotBlank() })
            feedback = "Key stored"
    }
    fun save(value: String) {
        saving = true
        scope.launch {
            if (withContext(Dispatchers.IO) { TrafficAlerts.vault.saveKey(context, value) }) {
                TrafficAlerts.changed()
                key = ""
                feedback = if (value.isBlank()) "Key removed" else "Key stored"
            } else feedback = "Secure storage unavailable"
            saving = false
        }
    }
    Text("Ontario 511", style = MaterialTheme.typography.titleMedium)
    Text("Save a key to check events, road conditions and regional alerts during drives. Matched hazards up to 10 km ahead are spoken.", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(key, { key = it }, modifier = Modifier.fillMaxWidth(), enabled = !saving,
        label = { Text("Ontario 511 API key") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation())
    Row {
        Button({ save(key.trim()) }, enabled = !saving && key.isNotBlank()) { Text("Save key") }
        TextButton({ save("") }, enabled = !saving) { Text("Remove key") }
    }
    if (feedback.isNotEmpty()) Text(feedback)
    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
    HorizontalDivider()
}
