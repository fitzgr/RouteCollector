package com.grant.routecollector.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.grant.routecollector.integration.DriveBuddyShadowClient

internal enum class CommaSettingsPage { SETTINGS, CSM, LIVE, STREAMS }

// Own the selected destination in a separate restartable composition scope.
// Map updates and receiver polling must not own or reset this navigation state.
@Composable
internal fun CommaSettingsNavigation(
    endpoint: String,
    token: String,
    telemetrySnapshot: DriveBuddyShadowClient.TelemetrySnapshot?,
    telemetryStatus: String,
    onCloseSettings: () -> Unit,
    stopRecordingForUpdate: suspend () -> Unit,
    settings: @Composable ((CommaSettingsPage) -> Unit) -> Unit,
) {
    var pageName by rememberSaveable { mutableStateOf(CommaSettingsPage.SETTINGS.name) }
    val page = CommaSettingsPage.valueOf(pageName)
    val navigate: (CommaSettingsPage) -> Unit = remember {
        { destination ->
            android.util.Log.d("DriveBuddyNavigation", "Comma settings destination: " + destination.name)
            pageName = destination.name
        }
    }
    val closePage = { navigate(CommaSettingsPage.SETTINGS) }
    BackHandler { if (page == CommaSettingsPage.SETTINGS) onCloseSettings() else closePage() }
    when (page) {
        CommaSettingsPage.SETTINGS -> settings(navigate)
        CommaSettingsPage.CSM -> CommaSoftwareManagerScreen(endpoint, closePage, stopRecordingForUpdate)
        CommaSettingsPage.LIVE -> LiveVehicleTelemetryScreen(endpoint, token, telemetrySnapshot, telemetryStatus, closePage)
        CommaSettingsPage.STREAMS -> TelemetryStreamsScreen(endpoint, token, closePage)
    }
}
