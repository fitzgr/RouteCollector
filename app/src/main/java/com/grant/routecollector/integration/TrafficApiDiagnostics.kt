package com.grant.routecollector.integration

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal enum class TrafficApiEndpoint(val provider: String, val label: String) {
    ON_EVENTS("511", "Events"),
    ON_CONDITIONS("511", "Conditions"),
    ON_ALERTS("511", "Alerts"),
    HERE_INCIDENTS("HERE", "Incidents"),
    HERE_FLOW("HERE", "Flow"),
    TOM_INCIDENTS("TomTom", "Incidents"),
    TOM_FLOW("TomTom", "Flow")
}

internal data class TrafficApiEntry(
    val endpoint: TrafficApiEndpoint,
    val status: String,
    val detail: String,
    val timeMillis: Long
)

internal data class TrafficApiSnapshot(
    val recent: List<TrafficApiEntry> = emptyList(),
    val latest: Map<TrafficApiEndpoint, TrafficApiEntry> = emptyMap()
)

/** In-memory diagnostics: never record credentials, URLs, GPS coordinates, or raw responses. */
internal open class TrafficApiJournal(private val clock: () -> Long = System::currentTimeMillis) {
    internal data class Ticket(val generation: Long, val id: Long, val endpoint: TrafficApiEndpoint)
    private val state = MutableStateFlow(TrafficApiSnapshot())
    val snapshot: StateFlow<TrafficApiSnapshot> = state
    val lookAhead = MutableStateFlow("Waiting for drive")
    private val inFlight = mutableMapOf<TrafficApiEndpoint, Long>()
    private var nextId = 0L
    private var generation = 0L
    private var active = false

    @Synchronized fun startDrive() {
        generation++
        active = true
        inFlight.clear()
        state.value = TrafficApiSnapshot()
        lookAhead.value = "Waiting for reliable road and heading"
    }

    @Synchronized fun stopDrive() {
        // Preserve completed diagnostics for review after parking, not as current traffic data.
        inFlight.keys.toList().forEach { endpoint ->
            append(TrafficApiEntry(endpoint, "Cancelled", "Drive stopped during check", clock()))
        }
        generation++
        active = false
        inFlight.clear()
        lookAhead.value = "Drive stopped — last checks only"
    }

    @Synchronized fun begin(endpoint: TrafficApiEndpoint): Ticket? {
        if (!active) return null
        val ticket = Ticket(generation, ++nextId, endpoint)
        inFlight[endpoint] = ticket.id
        append(TrafficApiEntry(endpoint, "Checking", "Checking live API", clock()))
        return ticket
    }

    @Synchronized fun finish(ticket: Ticket?, status: String, detail: String) {
        if (!active || ticket == null || ticket.generation != generation ||
            inFlight[ticket.endpoint] != ticket.id) return
        inFlight.remove(ticket.endpoint)
        append(TrafficApiEntry(ticket.endpoint, status, detail, clock()))
    }

    private fun append(entry: TrafficApiEntry) {
        val before = state.value
        state.value = TrafficApiSnapshot(
            recent = (listOf(entry) + before.recent).take(30),
            latest = before.latest + (entry.endpoint to entry)
        )
    }
}

internal object TrafficApiDiagnostics : TrafficApiJournal()
