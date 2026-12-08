package com.grant.routecollector.integration

internal enum class SpeedSource { CAR, GPS }

internal data class LiveSpeed(val kph: Float, val source: SpeedSource) {
    fun label() = "${kph.toInt()} km/h [$source]"
}

/** Uses monotonic time after validating the receiver's wall-clock timestamp. */
internal class LiveSpeedSelector(startedAt: Long) {
    private var missingSince = startedAt
    private var carKph: Float? = null
    private var freshUntil: Long? = null

    fun observe(snapshot: DriveBuddyShadowClient.TelemetrySnapshot?, wallNow: Long, now: Long) {
        val speed = snapshot?.fields?.get("vEgo")?.toFloatOrNull()?.times(3.6f)
        val expiry = freshUntil
        if (snapshot != null && snapshot.isFresh(wallNow) && speed != null && speed.isFinite() && speed >= 0f) {
            carKph = speed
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
            return carKph?.let { LiveSpeed(it, SpeedSource.CAR) }
        }
        return gpsKph?.takeIf { it.isFinite() && it >= 0f }?.let { LiveSpeed(it, SpeedSource.GPS) }
    }
}
