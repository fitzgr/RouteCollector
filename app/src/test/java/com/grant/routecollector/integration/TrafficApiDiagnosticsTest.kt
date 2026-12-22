package com.grant.routecollector.integration

import org.junit.Assert.*
import org.junit.Test

class TrafficApiDiagnosticsTest {
    @Test fun individualEndpointsAndBoundedRecentLog() {
        val journal = TrafficApiJournal { 123L }
        journal.startDrive()
        for (i in 1..20) {
            val ticket = journal.begin(TrafficApiEndpoint.ON_EVENTS)
            journal.finish(ticket, "OK $i", "HTTP 200")
        }
        val ticket = journal.begin(TrafficApiEndpoint.HERE_FLOW)
        journal.finish(ticket, "Budget paused", "Budget paused")
        val state = journal.snapshot.value
        assertEquals(30, state.recent.size)
        assertEquals("OK 20", state.latest[TrafficApiEndpoint.ON_EVENTS]?.status)
        assertEquals("Budget paused", state.latest[TrafficApiEndpoint.HERE_FLOW]?.status)
        assertEquals(123L, state.recent.first().timeMillis)
    }

    @Test fun stoppedAndSupersededRequestsCannotOverwriteCurrentDrive() {
        val journal = TrafficApiJournal()
        assertNull(journal.begin(TrafficApiEndpoint.TOM_FLOW))
        journal.startDrive()
        val old = journal.begin(TrafficApiEndpoint.TOM_FLOW)
        val current = journal.begin(TrafficApiEndpoint.TOM_FLOW)
        journal.finish(old, "Failed", "old request")
        assertEquals("Checking", journal.snapshot.value.latest[TrafficApiEndpoint.TOM_FLOW]?.status)
        journal.finish(current, "OK", "current request")
        journal.stopDrive()
        journal.finish(current, "Failed", "late response")
        assertEquals("OK", journal.snapshot.value.latest[TrafficApiEndpoint.TOM_FLOW]?.status)
        journal.startDrive()
        journal.finish(old, "Failed", "previous drive")
        assertTrue(journal.snapshot.value.recent.isEmpty())
    }
}
