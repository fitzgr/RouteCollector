package com.grant.routecollector.ui

import android.location.Location
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grant.routecollector.data.TrackingState
import com.grant.routecollector.integration.ApiBudget
import com.grant.routecollector.integration.HereTraffic
import kotlinx.coroutines.*

@Composable
internal fun HereTrafficSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cfg by remember { mutableStateOf(HereTraffic.config(context)) }
    var key by remember { mutableStateOf(HereTraffic.key(context)) }
    var keyStatus by remember { mutableStateOf("") }
    var monthly by remember { mutableStateOf(cfg.monthly.takeIf { it > 0 }?.toString().orEmpty()) }
    var daily by remember { mutableStateOf(cfg.daily.takeIf { it > 0 }?.toString().orEmpty()) }
    var testing by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf("") }
    val status by HereTraffic.status.collectAsStateWithLifecycle()
    val detail by HereTraffic.detail.collectAsStateWithLifecycle()
    val revision by ApiBudget.revision.collectAsStateWithLifecycle()
    val usage = remember(revision, cfg) { ApiBudget.usage(context, HereTraffic.PROVIDER) }
    fun save(v: HereTraffic.Config) { cfg = v; HereTraffic.save(context,v) }

    Text("HERE Technologies", style = MaterialTheme.typography.titleMedium)
    Text("Traffic Hazard Lookahead • read-only, experimental", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(key, { key = it; keyStatus = "Unsaved key"; save(cfg.copy(enabled = false)) },
        label = { Text("HERE Traffic API key") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    OutlinedButton(onClick = {
        keyStatus = if (HereTraffic.saveKey(context,key)) "Saved on this phone" else "Could not save key"
        cfg = HereTraffic.config(context)
    }) { Text("Save API key") }
    if (keyStatus.isNotBlank()) Text(keyStatus)
    HorizontalDivider()
    Text("API Cost Management", style = MaterialTheme.typography.titleMedium)
    Text("Enter the allowance confirmed for your plan, or a smaller trial request cap. No requests until configured. Counts are local attempts, not HERE billing.", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(monthly, { v -> if(v.all(Char::isDigit) && v.length <= 8) { monthly = v; save(cfg.copy(monthly = v.toIntOrNull() ?: 0)) } },
        label = { Text("Monthly request allowance") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(daily, { v -> if(v.all(Char::isDigit) && v.length <= 8) { daily = v; save(cfg.copy(daily = v.toIntOrNull() ?: 0)) } },
        label = { Text("Daily cap (blank = none)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Text("Automatic stop at ${cfg.percent}% of monthly allowance")
    Slider(value = cfg.percent.toFloat(), onValueChange = { save(cfg.copy(percent = it.toInt())) }, valueRange = 50f..100f, steps = 9)
    val ceiling = ApiBudget.ceiling(cfg.monthly, cfg.percent)
    val fraction = if (cfg.monthly > 0) (usage.total.toFloat()/cfg.monthly).coerceIn(0f,1f) else 0f
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
    Text("${usage.month} UTC: ${usage.total} attempts • ${usage.flow} flow / ${usage.incidents} incidents")
    Text("Today: ${usage.today} • Remaining before stop: ${(ceiling-usage.total).coerceAtLeast(0)}")
    if (cfg.monthly > 0 && usage.total >= ceiling) Text("Monthly budget paused", color = MaterialTheme.colorScheme.error)
    else if (fraction >= .75f) Text("Usage high — polling conservation active", color = MaterialTheme.colorScheme.error)
    if (cfg.daily > 0 && usage.today >= cfg.daily) Text("Daily budget paused", color = MaterialTheme.colorScheme.error)
    Text("Compare actual usage in HERE Platform > Usage. No account reconciliation in this build.", style = MaterialTheme.typography.bodySmall)
    HorizontalDivider()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Enable HERE traffic")
        Switch(cfg.enabled, { save(cfg.copy(enabled = it)) }, enabled = cfg.monthly > 0 && HereTraffic.key(context).isNotBlank())
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Traffic flow"); Switch(cfg.flow, { save(cfg.copy(flow = it)) })
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Traffic incidents"); Switch(cfg.incidents, { save(cfg.copy(incidents = it)) })
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Spoken HERE advisories"); Switch(cfg.voice, { save(cfg.copy(voice = it)) })
    }
    Text("Search radius: ${cfg.radius} km")
    Slider(value = cfg.radius.toFloat(), onValueChange = { save(cfg.copy(radius = it.toInt())) }, valueRange = 2f..10f, steps = 7)
    Text("Matched HERE hazards join the main traffic ticker alongside Ontario 511 and TomTom.", style = MaterialTheme.typography.bodySmall)
    Text("Status: $status")
    Text(detail, style = MaterialTheme.typography.bodySmall)
    val activeDrive by TrackingState.activeDriveId.collectAsStateWithLifecycle()
    OutlinedButton(enabled = !testing && activeDrive == null && cfg.monthly > 0 && HereTraffic.key(context).isNotBlank(), onClick = {
        testing = true
        scope.launch {
            try {
                val sample = Location("test").apply { latitude = 43.75; longitude = -79.25 }
                val result = withContext(Dispatchers.IO) {
                    listOf("flow","incidents").joinToString(" • ") { endpoint ->
                        try { val r = HereTraffic.fetch(context,endpoint,sample,null,null,2,test=true); "$endpoint HTTP 200 (${r.count} results)" }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { "$endpoint: ${HereTraffic.error(e)}" }
                    }
                }
                testStatus = result
            } finally { testing = false }
        }
    }) { Text(if (testing) "Testing..." else "Test both APIs (2 budgeted requests)") }
    if (testStatus.isNotBlank()) Text(testStatus)
    Text("Test uses a fixed Scarborough sample, not your current location. Live advisories require fresh data and an approximate same-name, same-direction road match. Coverage is incomplete; never rely on the app to detect all hazards.", style = MaterialTheme.typography.bodySmall)
}
