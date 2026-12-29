package com.grant.routecollector.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.grant.routecollector.data.TrackingState
import com.grant.routecollector.integration.CommaSoftwareManager
import com.grant.routecollector.integration.CommaUpdatePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CommaSoftwareManagerScreen(endpoint: String, onClose: () -> Unit, stopRecordingForUpdate: suspend () -> Unit) {
    val context = LocalContext.current
    val managerResult = remember(context) { runCatching { CommaSoftwareManager(context) } }
    val manager = managerResult.getOrNull()
    val pairingResult = remember(manager) {
        runCatching { requireNotNull(manager).let { it.publicKey() to it.fingerprint() } }
    }
    if (manager == null || pairingResult.isFailure) {
        androidx.activity.compose.BackHandler(onBack = onClose)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Comma 4 Software Manager", style = MaterialTheme.typography.titleLarge)
                val failure = managerResult.exceptionOrNull() ?: pairingResult.exceptionOrNull()
                Text("Unable to read saved SSH pairing (" + (failure?.javaClass?.simpleName ?: "unknown error") +
                    "). No pairing data was erased. Return to settings and retry.")
                TextButton(onClick = onClose) { Text("Close") }
            }
        }
        return
    }
    val scope = rememberCoroutineScope()
    val host = CommaUpdatePolicy.host(endpoint)
    var public by remember { mutableStateOf(pairingResult.getOrThrow().first) }
    var pin by remember { mutableStateOf(pairingResult.getOrThrow().second) }
    var installed by remember(host) { mutableStateOf<CommaSoftwareManager.Installed?>(null) }
    var candidate by remember(host) { mutableStateOf<String?>(null) }
    var confirmed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var console by remember { mutableStateOf("One-time SSH pairing required.") }
    fun run(label: String, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        console = label
        scope.launch {
            try { task() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { console = label + "\n" + (e.message ?: e.javaClass.simpleName).take(2500) }
            finally { busy = false }
        }
    }
    fun copy(value: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Comma software manager", value))
    }
    val canConnect = !busy && host != null && public.isNotBlank() && CommaUpdatePolicy.fingerprintPattern.matches(pin.trim())
    // Consume Back while a software operation is active, including the parent handler.
    androidx.activity.compose.BackHandler { if (!busy) onClose() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Comma 4 Software Manager", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(enabled = !busy, onClick = onClose) { Text("Close") }
            }
            Text("Comma IP: " + (host ?: "Discover or configure receiver first"))
            Text("One-time secure pairing", style = MaterialTheme.typography.titleMedium)
            if (public.isBlank()) Button(enabled = !busy, onClick = {
                run("Generating SSH key") {
                    public = withContext(Dispatchers.IO) { manager.generateKey() }
                    console = "Public key ready. Authorize it on your Comma."
                }
            }) { Text("Create SSH key") }
            else {
                Text("Copy only the public key, add it to your GitHub SSH keys, and refresh the authorized keys on the Comma. The private key stays encrypted on your phone.")
                OutlinedButton(enabled = !busy, onClick = { copy(public) }) { Text("Copy public SSH key") }
            }
            OutlinedTextField(value = pin, onValueChange = { pin = it; installed = null; candidate = null; confirmed = false },
                enabled = !busy, label = { Text("Verified host fingerprint (SHA256:...)") }, modifier = Modifier.fillMaxWidth())
            Text("Obtain the fingerprint from your existing trusted Termux SSH connection. A mismatched host key is rejected.", style = MaterialTheme.typography.bodySmall)
            if (host != null) OutlinedButton(enabled = !busy, onClick = { copy("ssh-keygen -F $host | ssh-keygen -lf -") }) { Text("Copy Termux fingerprint command") }
            HorizontalDivider()
            Text("Installed: " + (installed?.sha?.take(7) ?: "Not checked"))
            Text("Branch: " + (installed?.branch ?: "Unknown"))
            Text("Validated update: " + (candidate?.take(7) ?: "Not checked"))
            Text("Update channel: DB telemetry receiver", style = MaterialTheme.typography.bodySmall)
            Text("Vehicle status: " + if (installed?.offroad == true) "Offroad confirmed at last check" else "Not confirmed offroad")
            Button(enabled = canConnect, onClick = {
                run("Checking Comma and GitHub validation") {
                    installed = null; candidate = null; confirmed = false
                    installed = withContext(Dispatchers.IO) { manager.inspect(requireNotNull(host), pin.trim()) }
                    candidate = withContext(Dispatchers.IO) { manager.validatedCandidate() }
                    console = if (installed?.sha == candidate) "Already on validated version."
                        else if (installed?.offroad != true) "Validated candidate found. Native offroad has not been confirmed; installation and restart are blocked. Download only, or check again while parked with ignition off and Comma powered."
                        else "Validated candidate found. Download separately; install only when stationary, disengaged and native offroad is confirmed."
                }
            }) { Text("Check for updates") }
            OutlinedButton(enabled = canConnect && candidate != null && installed != null && candidate != installed?.sha, onClick = {
                run("Downloading validated receiver update (no activation)") {
                    console = withContext(Dispatchers.IO) {
                        manager.prepare(requireNotNull(host), pin.trim(), requireNotNull(installed).sha, requireNotNull(candidate))
                    }
                }
            }) { Text("Download update only") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = confirmed, enabled = !busy, onCheckedChange = { confirmed = it })
                Text("Vehicle stationary, openpilot disengaged, Comma powered. Native offroad checks must pass. Install stops Drive Buddy recording automatically.")
            }
            Button(enabled = canConnect && confirmed && installed?.offroad == true && candidate != null && candidate != installed?.sha, onClick = {
                run("Stopping Drive Buddy recording and installing validated receiver update") {
                    stopRecordingForUpdate()
                    check(TrackingState.activeDriveId.value == null) { "Drive Buddy recording is still active; installation cancelled" }
                    console = "Installing validated receiver update"
                    val target = requireNotNull(candidate)
                    val old = requireNotNull(installed).sha
                    val output = withContext(Dispatchers.IO) { manager.install(requireNotNull(host), pin.trim(), old, target) }
                    installed = withContext(Dispatchers.IO) { manager.inspect(requireNotNull(host), pin.trim()) }
                    check(installed?.sha == target) { "Installed version could not be verified" }
                    console = "Installed " + target.take(7) + ". Restart separately to load receiver.\n" + output.takeLast(2000)
                    confirmed = false
                }
            }) { Text("Install validated receiver update") }
            OutlinedButton(enabled = canConnect && confirmed && installed?.offroad == true, onClick = {
                run("Requesting Comma restart") {
                    check(TrackingState.activeDriveId.value == null) { "Stop Drive Buddy recording first" }
                    try { withContext(Dispatchers.IO) { manager.restart(requireNotNull(host), pin.trim()) } }
                    finally { installed = null; candidate = null; confirmed = false }
                    console = "Restart command returned. Check for updates again after Comma reconnects."
                }
            }) { Text("Restart Comma 4") }
            Text("Downloads do not activate code. Installation and restart require a fresh native safety check; ignition-on operation is permitted only if the Comma confirms it is safe. Only validated fast-forward changes within the read-only receiver are eligible, plus the single pinned DB telemetry transition with its exact reviewed launcher and CI files. No forced updates, arbitrary commands or automatic restart.", style = MaterialTheme.typography.bodySmall)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Installation console", style = MaterialTheme.typography.titleMedium)
            Text(console, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { copy(console) }) { Text("Copy console") }
        }
    }
}
