package com.grant.routecollector.integration

import android.content.Context
import com.grant.routecollector.data.TrackingState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal class CommaDisplayMonitor(context: Context, scope: CoroutineScope, resumed: MutableStateFlow<Boolean>) {
    private data class Receiver(val endpoint: String, val token: String)

    private val speed = MutableStateFlow<Float?>(null)
    val vehicleSpeed = speed.asStateFlow()
    private var telemetry: DriveBuddyShadowClient.TelemetrySnapshot? = null
    private val queue = SignQueue()
    private val pending = MutableStateFlow<SignSuggestion?>(null)
    val suggestion = pending.asStateFlow()

    fun freshSpeed() = telemetry?.freshVehicleSpeed(System.currentTimeMillis())

    fun resolve(suggestion: SignSuggestion) {
        queue.resolve(suggestion)
        pending.value = queue.first
    }

    init {
        val prefs = context.getSharedPreferences("drivebuddy_shadow", Context.MODE_PRIVATE)
        scope.launch {
            combine(resumed, TrackingState.activeDriveId, TrackingState.shadowSettingsRevision) { foreground, driveId, _ ->
                val endpoint = prefs.getString("endpoint", "").orEmpty().trim()
                val token = prefs.getString("token", "").orEmpty()
                Receiver(endpoint, token).takeIf {
                    (foreground || driveId != null) && endpoint.endsWith("/v1/advisory") &&
                        (endpoint.startsWith("http://") || endpoint.startsWith("https://")) && token.length >= 16
                }
            }.distinctUntilChanged().collectLatest { receiver ->
                telemetry = null
                speed.value = null
                if (receiver != null) poll(DriveBuddyShadowClient(receiver.endpoint, receiver.token))
            }
        }
    }

    private suspend fun poll(client: DriveBuddyShadowClient) = coroutineScope {
        launch {
            while (true) {
                telemetry = read { client.readTelemetry() }
                delay(750)
            }
        }
        launch {
            while (true) {
                speed.value = freshSpeed()
                delay(200)
            }
        }
        launch {
            val backoff = ReceiverBackoff(1500L)
            while (true) {
                val reports = read { client.readSignSuggestions() }
                reports?.forEach(queue::offer)
                pending.value = queue.first
                delay(backoff.nextDelay(reports != null))
            }
        }
    }

    private suspend fun <T> read(block: () -> T): T? = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
