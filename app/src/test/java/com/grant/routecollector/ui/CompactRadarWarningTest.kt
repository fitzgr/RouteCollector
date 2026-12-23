package com.grant.routecollector.ui

import com.grant.routecollector.integration.BlindspotIndicators
import com.grant.routecollector.integration.BlindspotSignal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactRadarWarningTest {
    @Test fun noPeriodicOverlayForMonitoringOrMissingData() {
        for (now in listOf(0L, 500L, 60_000L, 120_000L)) {
            assertFalse(radarWarningVisible(BlindspotIndicators.test(emptySet()), now, 0L))
            assertFalse(radarWarningVisible(BlindspotIndicators(), now, 0L))
        }
    }

    @Test fun everyIndividualDetectionStillOpensWarningAndClearingClosesIt() {
        for (signal in BlindspotSignal.entries) {
            assertTrue(radarWarningVisible(BlindspotIndicators.test(setOf(signal)), 60_000L, 0L))
            assertFalse(radarWarningVisible(BlindspotIndicators.test(emptySet()), 60_001L, 0L))
        }
    }

    @Test fun existingTemporaryDismissalRemainsIntact() {
        val detected = BlindspotIndicators.test(setOf(BlindspotSignal.LEFT_BLINDSPOT))
        assertFalse(radarWarningVisible(detected, 9_999L, 10_000L))
        assertTrue(radarWarningVisible(detected, 10_000L, 10_000L))
    }
}
