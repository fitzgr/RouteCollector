package com.grant.routecollector.integration

import org.junit.Assert.*
import org.junit.Test

class HereTrafficPolicyTest {
    @Test fun budgetCeiling() {
        assertEquals(900, ApiBudget.ceiling(1000,90))
        assertEquals(0, ApiBudget.ceiling(0,90))
    }
    @Test fun forwardGeometryAndOppositeDirection() {
        val a = TrafficPoint(43.01,-79.0)
        val b = TrafficPoint(43.02,-79.0)
        assertNotNull(HereTraffic.aheadDistance(43.0,-79.0,0.0,a,b,5000.0))
        assertNull(HereTraffic.aheadDistance(43.0,-79.0,0.0,b,a,5000.0))
        assertNull(HereTraffic.aheadDistance(43.0,-79.0,180.0,a,b,5000.0))
        assertNull(HereTraffic.aheadDistance(43.0,-79.01,0.0,a,b,5000.0))
    }
}
