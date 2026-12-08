package com.grant.routecollector.integration

import android.content.Context
import android.os.SystemClock
import com.grant.routecollector.data.TrackingState
import com.grant.routecollector.service.DriveSessionCommands
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class EngineRouteMonitor(private val context: Context, scope: CoroutineScope) {
    private data class Receiver(val endpoint: String, val token: String)

    private val prefs = context.getSharedPreferences("route_collection", Context.MODE_PRIVATE)
    private val receiverPrefs = context.getSharedPreferences("drivebuddy_shadow", Context.MODE_PRIVATE)
    val activityResumed = MutableStateFlow(false)
    private val enabledState = MutableStateFlow(prefs.getBoolean("engine_auto_enabled", true))
    val enabled = enabledState.asStateFlow()
    private val statusState = MutableStateFlow("Waiting for vehicle engine status")
    val status = statusState.asStateFlow()

    init {
        scope.launch {
            combine(activityResumed, TrackingState.activeDriveId) { resumed, driveId ->
                resumed || driveId != null
            }.distinctUntilChanged().combine(TrackingState.shadowSettingsRevision) { monitoring, _ ->
                monitoring to configuredReceiver()
            }.distinctUntilChanged().combine(enabled) { (monitoring, receiver), enabled ->
                Triple(monitoring, receiver, enabled)
            }.collectLatest { (monitoring, receiver, enabled) ->
                when {
                    !enabled -> statusState.value = "Off"
                    !monitoring -> statusState.value = "Paused while Drive Buddy is in the background"
                    !receiver.endpoint.endsWith("/v1/advisory") -> statusState.value = "Waiting for Comma receiver settings"
                    else -> monitor(receiver)
                }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("engine_auto_enabled", enabled).apply()
        enabledState.value = enabled
    }

    private fun configuredReceiver() = Receiver(
        receiverPrefs.getString("endpoint", "").orEmpty().trim(),
        receiverPrefs.getString("token", "").orEmpty(),
    )

    private suspend fun monitor(receiver: Receiver) {
        val client = try {
            DriveBuddyShadowClient(receiver.endpoint, receiver.token)
        } catch (_: IllegalArgumentException) {
            statusState.value = "Waiting for Comma receiver settings"
            return
        }
        val state = EngineAutoCollection()
        val backoff = ReceiverBackoff(1000L)
        statusState.value = "Waiting for vehicle engine status"
        while (true) {
            var connected = true
            var unsupported = false
            val sample = try {
                withContext(Dispatchers.IO) { client.readTelemetry() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connected = false
                unsupported = e.message == "HTTP 404" || e.message == "HTTP 501"
                null
            }
            if (!enabled.value || configuredReceiver() != receiver) return
            val now = System.currentTimeMillis()
            val driveId = TrackingState.activeDriveId.value
            val canStart = activityResumed.value && DriveSessionCommands.hasLocationPermission(context)
            statusState.value = when {
                unsupported -> "Waiting for a receiver with read-only vehicle telemetry"
                !connected -> "Waiting for Comma telemetry connection"
                sample == null || !sample.isFresh(now) -> "Waiting for fresh vehicle engine status"
                sample.engineRunning == null -> "Waiting for a supported engine or ignition signal from Comma"
                driveId == null && !canStart -> "Auto-start needs Drive Buddy open and precise location permission"
                sample.engineRunning -> "Engine on"
                else -> "Engine off reported"
            }
            when (state.observe(sample, now, SystemClock.elapsedRealtime(), driveId)) {
                EngineAutoCollection.Action.START -> if (canStart) DriveSessionCommands.start(context)
                EngineAutoCollection.Action.STOP -> if (driveId != null) DriveSessionCommands.stop(context, driveId)
                null -> Unit
            }
            delay(backoff.nextDelay(connected))
        }
    }
}
