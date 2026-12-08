package com.grant.routecollector.integration

internal class ReceiverBackoff(private val intervalMs: Long) {
    private var retryMs = intervalMs

    fun nextDelay(connected: Boolean): Long {
        if (connected) {
            retryMs = intervalMs
            return intervalMs
        }
        retryMs = (retryMs * 2).coerceAtMost(8000L)
        return retryMs
    }
}
