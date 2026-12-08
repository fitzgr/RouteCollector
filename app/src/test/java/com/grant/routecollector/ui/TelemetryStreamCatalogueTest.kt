package com.grant.routecollector.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryStreamCatalogueTest {
    private val catalogue = TelemetryStreamCatalogue

    @Test fun mainTabsKeepTheirRequestedOrder() {
        assertEquals(
            listOf("carState", "controlsState", "radarState", "modelV2", "liveLocationKalman", "navInstruction"),
            catalogue.mainStreams,
        )
        assertTrue(catalogue.mainStreams.all { catalogue.fieldsFor(it).isNotEmpty() })
    }

    @Test fun moreMenuCompletesThePinnedServiceRegistryWithoutDuplicates() {
        val allStreams = catalogue.mainStreams + catalogue.moreStreams
        assertEquals(73, allStreams.size)
        assertEquals(allStreams.size, allStreams.toSet().size)
        assertTrue(catalogue.moreStreams.containsAll(listOf("can", "sendcan", "navRoute", "customReservedRawData2")))
    }

    @Test fun fieldVisibilityIsScopedToItsStreamAndKeepsFieldOrder() {
        val hidden = setOf(
            catalogue.fieldKey("carState", "brakePressed"),
            catalogue.fieldKey("driverMonitoringState", "isDistracted"),
        )
        assertEquals(
            catalogue.fieldsFor("carState").filterNot { it == "brakePressed" },
            catalogue.visibleFields("carState", hidden),
        )
        assertFalse("isDistracted" in catalogue.visibleFields("driverMonitoringState", hidden))
        assertEquals(catalogue.fieldsFor("radarState"), catalogue.visibleFields("radarState", hidden))
        assertTrue(catalogue.visibleFields("can", hidden).isEmpty())
        assertTrue(catalogue.visibleFields("unknown", hidden).isEmpty())
    }
}
