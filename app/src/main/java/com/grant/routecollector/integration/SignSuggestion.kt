package com.grant.routecollector.integration

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONObject

internal data class SignSuggestion(
    val id: String,
    val capturedAtMs: Long,
    val speedKph: Int,
    val kind: String,
    val confidence: Double,
    val latitude: Double,
    val longitude: Double,
    val bearing: Int,
) {
    companion object {
        fun parse(item: JSONObject, now: Long): SignSuggestion? {
            val id = item.opt("id") as? String ?: return null
            val stamp = item.opt("capturedAtMs").let {
                when (it) { is Long -> it; is Int -> it.toLong(); else -> return null }
            }
            val speed = item.opt("speedKph") as? Int ?: return null
            val kind = item.opt("kind") as? String ?: return null
            val confidence = (item.opt("confidence") as? Number)?.toDouble() ?: return null
            val lat = (item.opt("latitude") as? Number)?.toDouble() ?: return null
            val lon = (item.opt("longitude") as? Number)?.toDouble() ?: return null
            val bearing = item.opt("bearing") as? Int ?: return null
            if (!id.matches(Regex("[A-Za-z0-9_-]{1,64}")) || stamp !in now - 60_000..now + 2500 ||
                speed !in 20..130 || kind !in setOf("zone_begins", "advance") ||
                confidence !in 0.8..1.0 || lat !in -90.0..90.0 || lon !in -180.0..180.0 ||
                bearing !in 0..359) return null
            return SignSuggestion(id, stamp, speed, kind, confidence, lat, lon, bearing)
        }
    }

    fun duplicates(other: SignSuggestion): Boolean {
        if (id == other.id) return true
        if (speedKph != other.speedKph || kind != other.kind) return false
        val angle = kotlin.math.abs(bearing - other.bearing)
        if (minOf(angle, 360 - angle) > 30) return false
        val lat = Math.toRadians(latitude)
        val otherLat = Math.toRadians(other.latitude)
        val a = sin((otherLat - lat) / 2).let { it * it } +
            cos(lat) * cos(otherLat) * sin(Math.toRadians(other.longitude - longitude) / 2).let { it * it }
        return 12_742_000 * atan2(sqrt(a), sqrt((1 - a).coerceAtLeast(0.0))) <= 40
    }
}

internal class SignQueue {
    private val seen = ArrayDeque<SignSuggestion>()
    private val pending = ArrayDeque<SignSuggestion>()
    val first get() = pending.firstOrNull()

    fun offer(suggestion: SignSuggestion) {
        if (pending.size >= 12 || seen.any(suggestion::duplicates) || pending.any(suggestion::duplicates)) return
        pending.addLast(suggestion)
    }

    fun resolve(suggestion: SignSuggestion) {
        if (!pending.remove(suggestion)) return
        seen.addLast(suggestion)
        if (seen.size > 256) seen.removeFirst()
    }
}

internal fun canReviewSign(carKph: Float?, freshGpsKph: Float?): Boolean =
    (carKph != null || freshGpsKph != null) &&
        (carKph == null || carKph == 0f) &&
        (freshGpsKph == null || freshGpsKph == 0f)
