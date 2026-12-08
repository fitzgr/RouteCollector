package com.grant.routecollector.integration

internal class EngineAutoCollection {
    enum class Action { START, STOP }

    private var confirmedRunning: Boolean? = null
    private var lastCapture: Long? = null
    private var lastReceived: Long? = null
    private var offSince: Long? = null
    private var offCapture: Long? = null
    private var observedDriveId: Long? = null

    fun observe(
        sample: DriveBuddyShadowClient.TelemetrySnapshot?,
        nowMs: Long,
        elapsedMs: Long,
        driveId: Long?,
    ): Action? {
        if (driveId != observedDriveId || lastReceived?.let { elapsedMs - it > MAX_GAP_MS } == true) {
            clearOffWindow()
        }
        observedDriveId = driveId
        val running = sample?.engineRunning
        if (sample == null || running == null || !sample.isFresh(nowMs)) {
            clearOffWindow()
            return null
        }
        val captured = sample.capturedAtMs
        val previousCapture = lastCapture
        if (previousCapture != null && captured <= previousCapture) {
            if (captured < previousCapture) clearOffWindow()
            return null
        }
        if (previousCapture != null && captured - previousCapture > MAX_GAP_MS) clearOffWindow()
        lastCapture = captured
        lastReceived = elapsedMs

        if (running) {
            clearOffWindow()
            val started = confirmedRunning == false
            confirmedRunning = true
            return Action.START.takeIf { started && driveId == null }
        }
        if (confirmedRunning != true) {
            confirmedRunning = false
            return null
        }
        val since = offSince ?: elapsedMs.also { offSince = it }
        val firstCapture = offCapture ?: captured.also { offCapture = it }
        if (elapsedMs - since < STOP_DEBOUNCE_MS || captured - firstCapture < STOP_DEBOUNCE_MS) return null
        confirmedRunning = false
        clearOffWindow()
        return Action.STOP.takeIf { driveId != null }
    }

    private fun clearOffWindow() {
        offSince = null
        offCapture = null
    }

    private companion object {
        const val MAX_GAP_MS = 2500L
        const val STOP_DEBOUNCE_MS = 5000L
    }
}
