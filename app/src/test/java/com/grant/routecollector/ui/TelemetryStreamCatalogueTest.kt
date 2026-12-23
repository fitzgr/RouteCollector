package com.grant.routecollector.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.grant.routecollector.integration.DriveBuddyShadowClient.TelemetrySnapshot

class TelemetryStreamCatalogueTest {
    private val catalogue = TelemetryStreamCatalogue

    @Test fun consoleDeduplicatesRepeatedPollsAndKeepsOnlyRecentSamples() {
        val sample = TelemetrySnapshot(1, mapOf("vEgo" to "12.5"))
        var console = TelemetryConsole().receive(sample).receive(sample)
        assertEquals(listOf(sample), console.events)
        for (stamp in 2L..130L) console = console.receive(sample.copy(capturedAtMs = stamp))
        assertEquals(120, console.events.size)
        assertEquals(11L, console.events.first().capturedAtMs)
        assertEquals(130L, console.latest?.capturedAtMs)
        assertTrue(console.renderedEvents().first().endsWith("vEgo=12.5"))
    }

    @Test fun blindspotReadingsNeverTreatMissingOrDisabledRadarAsClear() {
        val sample = mapOf("leftAdjacent" to "false", "rightApproaching" to "true",
            "bsmAdjacentEnabled" to "false", "bsmApproachingEnabled" to "true")
        assertEquals("Unavailable", blindspotTelemetryValue(sample, "leftAdjacent"))
        assertEquals("Detected (true)", blindspotTelemetryValue(sample, "rightApproaching"))
        assertEquals("Unavailable", blindspotTelemetryValue(sample, "leftApproaching"))
        assertEquals("Not detected (false)", blindspotTelemetryValue(sample + ("bsmAdjacentEnabled" to "true"), "leftAdjacent"))
        assertTrue(catalogue.fieldsFor("carState").containsAll(blindspotTelemetryFields.keys))
    }

    @Test fun mainTabsKeepTheirRequestedOrder() {
        assertEquals(
            listOf("carState", "controlsState", "radarState", "modelV2", "liveLocationKalman", "navInstruction"),
            catalogue.mainStreams,
        )
        assertTrue(catalogue.mainStreams.all { catalogue.fieldsFor(it).isNotEmpty() })
    }

    @Test fun moreMenuCompletesThePinnedServiceRegistryWithoutDuplicates() {
        val allStreams = catalogue.mainStreams + catalogue.moreStreams
        assertEquals(74, allStreams.size)
        assertEquals(allStreams.size, allStreams.toSet().size)
        assertTrue(catalogue.moreStreams.containsAll(listOf("can", "sendcan", "navRoute", "customReservedRawData2")))
    }

    @Test fun onlyMappedStreamsArePolled() {
        assertEquals(setOf("carState", "controlsState", "radarState", "driverMonitoringState", "driverStateV2", "selfdriveState", "longitudinalPlan"), catalogue.liveStreams)
        assertTrue(catalogue.fieldsFor("radarState").contains("leadOne.present"))
        assertTrue(catalogue.fieldsFor("can").isEmpty())
        assertTrue(catalogue.fieldsFor("carState").containsAll(listOf("cruiseState.speed", "cruiseState.speedCluster", "vCruise", "vCruiseCluster", "toyotaCanSpeedKph", "toyotaCanSpeedCapturedAtMs")))
        assertTrue(catalogue.fieldsFor("radarState").contains("leadOne.dRel"))
        assertTrue(catalogue.fieldsFor("driverMonitoringState").contains("visionPolicyState.isDistracted"))
    }
}
