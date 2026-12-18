package com.grant.routecollector.integration

/** Bounded, read-only diagnostic history. Never feeds the live detection indicators. */
internal data class RadarDiagnosticJournal(
    val lastSample: RawRadarDiagnostics? = null,
    val receivedWallMs: Long? = null,
    val receivedElapsedMs: Long? = null,
    val requestDurationMs: Long? = null,
    val lastOutcome: String = "No response yet",
    val transitions: List<String> = emptyList(),
) {
    fun response(sample: RawRadarDiagnostics?, wallMs: Long, elapsedMs: Long, durationMs: Long): RadarDiagnosticJournal {
        val outcome = sample?.diagnosticReason(wallMs) ?: "Response has no trusted car state"
        val entry = "$wallMs | $outcome | request=${durationMs}ms | radar age=${sample?.radarCapturedAtMs?.let { wallMs - it } ?: "missing"}ms"
        return copy(lastSample = sample, receivedWallMs = wallMs, receivedElapsedMs = elapsedMs,
            requestDurationMs = durationMs, lastOutcome = outcome,
            transitions = appendTransition(outcome, entry))
    }

    fun failure(reason: String, wallMs: Long, elapsedMs: Long): RadarDiagnosticJournal {
        val outcome = "Request failed: $reason"
        val since = receivedElapsedMs?.let { (elapsedMs - it).coerceAtLeast(0L) }
        return copy(lastOutcome = outcome,
            transitions = appendTransition(outcome, "$wallMs | $outcome | last response age=${since ?: "unknown"}ms"))
    }

    private fun appendTransition(outcome: String, entry: String): List<String> =
        if (outcome == lastOutcome && transitions.isNotEmpty()) transitions
        else (transitions + entry).takeLast(30)

    fun radarAge(nowWallMs: Long): String =
        lastSample?.radarCapturedAtMs?.let { "${nowWallMs - it} ms" } ?: "missing"

    fun responseAge(nowElapsedMs: Long): String =
        receivedElapsedMs?.let { "${(nowElapsedMs - it).coerceAtLeast(0L)} ms" } ?: "none"

    fun report(nowWallMs: Long, nowElapsedMs: Long, telemetryStatus: String): String = buildString {
        appendLine("Drive Buddy raw radar diagnostics (read-only)")
        appendLine("Phone time (epoch ms): $nowWallMs")
        appendLine("Telemetry status: $telemetryStatus")
        appendLine("Last request outcome: $lastOutcome")
        appendLine("Time since last successful response: ${responseAge(nowElapsedMs)}")
        appendLine("Last request duration: ${requestDurationMs?.let { "$it ms" } ?: "unknown"}")
        appendLine("Last response phone timestamp (epoch ms): ${receivedWallMs ?: "missing"}")
        appendLine("Car state timestamp (epoch ms): ${lastSample?.carStateCapturedAtMs ?: "missing"}")
        appendLine("Radar timestamp (epoch ms): ${lastSample?.radarCapturedAtMs ?: "missing"}")
        appendLine("Radar data age by phone clock: ${radarAge(nowWallMs)}")
        appendLine("Radar freshness: ${lastSample?.diagnosticReason(nowWallMs) ?: "No trusted sample"}")
        val gap = receivedWallMs?.let { received -> lastSample?.let { received - it.carStateCapturedAtMs } }
        appendLine("Apparent phone/Comma time gap at receipt: ${gap?.let { "$it ms" } ?: "unknown"} (includes sample/network delay; not exact clock offset)")
        appendLine("Last received booleans (may be stale): ${lastSample?.rawDiagnosticValues() ?: "none"}")
        appendLine("Freshness cutoffs unchanged: radar 2000 ms; car state 2500 ms")
        appendLine("Recent outcome transitions (max 30; phone epoch ms):")
        if (transitions.isEmpty()) appendLine("None")
        else transitions.forEach { appendLine(it) }
    }
}
