package com.grant.routecollector.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TelemetryStreamsScreen(onClose: () -> Unit) {
    val catalogue = TelemetryStreamCatalogue
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences("telemetry_stream_display", Context.MODE_PRIVATE)
    }
    var hiddenFields by remember(preferences) {
        mutableStateOf(preferences.getStringSet("hidden_fields", emptySet()).orEmpty().toSet())
    }
    var stream by rememberSaveable { mutableStateOf(catalogue.mainStreams.first()) }
    var showCatalogue by rememberSaveable { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    val mainTab = catalogue.mainStreams.indexOf(stream)
    val fields = catalogue.fieldsFor(stream)

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Telemetry Streams", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ScrollableTabRow(
                        selectedTabIndex = mainTab.coerceAtLeast(0),
                        modifier = Modifier.weight(1f),
                        edgePadding = 0.dp,
                        indicator = { positions ->
                            if (mainTab >= 0) {
                                with(TabRowDefaults) {
                                    SecondaryIndicator(Modifier.tabIndicatorOffset(positions[mainTab]))
                                }
                            }
                        },
                    ) {
                        catalogue.mainStreams.forEach { name ->
                            Tab(selected = stream == name, onClick = { stream = name }, text = { Text(name) })
                        }
                    }
                    Box {
                        TextButton(onClick = { showMore = true }) { Text("More") }
                        DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                            catalogue.moreStreams.forEach { name ->
                                DropdownMenuItem(
                                    text = { Text(name) },
                                    onClick = {
                                        stream = name
                                        showMore = false
                                    },
                                )
                            }
                        }
                    }
                }
                key(stream) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item {
                            Text(stream, style = MaterialTheme.typography.headlineSmall)
                            Text("Unverified · No live data connected")
                            Text("Read-only catalogue · ${catalogue.schemaVersion}", style = MaterialTheme.typography.bodySmall)
                            if (fields.isNotEmpty()) {
                                TextButton(onClick = { showCatalogue = !showCatalogue }) {
                                    Text(if (showCatalogue) "Done" else "Safety field catalogue")
                                }
                            }
                        }
                        if (fields.isEmpty()) {
                            item { Text("No safety fields catalogued for this stream.") }
                        } else if (showCatalogue) {
                            item { Text("Choose which fields to display on this device.") }
                            items(fields, key = { it }) { field ->
                                val key = catalogue.fieldKey(stream, field)
                                val visible = key !in hiddenFields
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .toggleable(visible, role = Role.Switch) { checked ->
                                            hiddenFields = if (checked) hiddenFields - key else hiddenFields + key
                                            preferences.edit().putStringSet("hidden_fields", hiddenFields).apply()
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(field, Modifier.weight(1f))
                                    Switch(checked = visible, onCheckedChange = null)
                                }
                            }
                        } else {
                            val visibleFields = catalogue.visibleFields(stream, hiddenFields)
                            if (visibleFields.isEmpty()) {
                                item { Text("All catalogued fields are hidden.") }
                            }
                            items(visibleFields, key = { it }) { field ->
                                Text(field, style = MaterialTheme.typography.labelLarge)
                                Text("Unavailable", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
