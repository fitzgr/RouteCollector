package com.grant.routecollector.integration

import kotlin.math.roundToInt

internal enum class SpeedSource { CAR, GPS }

internal data class LiveSpeed(val kph: Float, val source: SpeedSource, val clusterEstimateKph: Float? = null) {
    val displayKph: Int get() = (clusterEstimateKph ?: kph).roundToInt()
    val displaySource: String get() = if (clusterEstimateKph != null) "CAR EST" else source.name
    fun label() = "${displayKph} km/h [$displaySource]"
}

/** Uses monotonic time after validating the receiver's wall-clock timestamp. */
internal class LiveSpeedSelector(startedAt: Long) {
    private var missingSince = startedAt
    private var carKph: Float? = null
    private var clusterEstimateKph: Float? = null
    private var freshUntil: Long? = null

    fun observe(snapshot: DriveBuddyShadowClient.TelemetrySnapshot?, wallNow: Long, now: Long) {
        val speed = snapshot?.fields?.get("vEgo")?.toFloatOrNull()?.times(3.6f)
        val expiry = freshUntil
        if (snapshot != null && snapshot.isFresh(wallNow) && speed != null && speed.isFinite() && speed >= 0f) {
            carKph = speed
            clusterEstimateKph = snapshot.fields["vEgoCluster"]?.toFloatOrNull()?.times(3.6f)
                ?.takeIf { it.isFinite() && it >= 0f && (it > 0f || speed == 0f) }
            freshUntil = now + (snapshot.capturedAtMs - wallNow) + 2_501L
        } else if (expiry != null) {
            missingSince = minOf(now, expiry)
            freshUntil = null
        }
    }

    fun select(now: Long, gpsKph: Float?): LiveSpeed? {
        val expiry = freshUntil
        if (expiry != null && now >= expiry) {
            missingSince = expiry
            freshUntil = null
        }
        if (freshUntil != null || now - missingSince < 3_000L) {
            return carKph?.let { LiveSpeed(it, SpeedSource.CAR, clusterEstimateKph) }
        }
        return gpsKph?.takeIf { it.isFinite() && it >= 0f }?.let { LiveSpeed(it, SpeedSource.GPS) }
    }
}
