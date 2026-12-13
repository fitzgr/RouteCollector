package com.grant.routecollector.integration

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CommaDiscoveryTest {
    @Test fun reconnectRetriesAreFastAndBounded() {
        assertEquals(listOf(15000L, 2000L, 4000L, 8000L, 15000L, 15000L),
            (0..5).map(CommaDiscovery::retryDelayMs))
        assertEquals(15000L, CommaDiscovery.retryDelayMs(100))
    }

    @Test fun recognizesSamsungAndBridgedHotspotNames() {
        for (name in listOf("wlan1", "swlan0", "ap0", "ap_br0", "br_ap0", "bridge0")) {
            assertTrue(name, CommaDiscovery.hotspotInterfaceName(name))
        }
        for (name in listOf("rmnet_data0", "tun0", "lo", "eth0")) {
            assertFalse(name, CommaDiscovery.hotspotInterfaceName(name))
        }
    }
    @Test fun samsungManagedSoftwareWlanIsEligibleButOtherManagedNetworksAreNot() {
        assertTrue(CommaDiscovery.eligibleInterface("swlan0", true, false, true))
        assertTrue(CommaDiscovery.samsungManagedHotspot("swlan0", true))
        assertFalse(CommaDiscovery.eligibleInterface("swlan0", false, false, true))
        assertFalse(CommaDiscovery.eligibleInterface("swlan0", true, true, true))
        assertFalse(CommaDiscovery.eligibleInterface("wlan0", true, false, true))
        assertFalse(CommaDiscovery.eligibleInterface("rmnet_data0", true, false, true))
        assertFalse(CommaDiscovery.eligibleInterface("tun0", true, false, true))
        val peers = CommaDiscovery.candidates("10.215.116.89", 24)
        assertEquals(253, peers.size)
        assertTrue("10.215.116.59" in peers)
        assertFalse("10.215.116.89" in peers)
        assertFalse("10.215.16.59" in peers)
    }
    @Test fun onlyLocalReceiverUrls() {
        assertEquals("10.217.130.59", CommaDiscovery.configuredHost("http://10.217.130.59:8765/v1/advisory"))
        assertNull(CommaDiscovery.configuredHost("http://8.8.8.8:8765/v1/advisory"))
        assertNull(CommaDiscovery.configuredHost("http://192.168.1.2:80/v1/advisory"))
        assertNull(CommaDiscovery.configuredHost("http://192.168.1.2:8765/v1/advisory?x=1"))
    }
    @Test fun boundedSubnetExcludesOwnNetworkAndBroadcast() {
        val peers = CommaDiscovery.candidates("10.217.130.1", 24)
        assertEquals(253, peers.size)
        assertEquals("10.217.130.2", peers.first())
        assertEquals("10.217.130.254", peers.last())
        assertEquals(listOf("192.168.2.10"), CommaDiscovery.candidates("192.168.2.9", 30))
        assertTrue(CommaDiscovery.candidates("192.168.2.1", 16).isEmpty())
        assertTrue(CommaDiscovery.candidates("8.8.8.8", 24).isEmpty())
    }
    @Test fun checksReadOnlyReceiverSchemaEvenWhenCarAsleep() {
        assertTrue(CommaDiscovery.receiverSignature(401 to JSONObject("""{"error":"unauthorized","appliedToVehicle":false}""")))
        assertFalse(CommaDiscovery.receiverSignature(401 to JSONObject("""{"error":"unauthorized"}""")))
        val payload = JSONObject("""{"schema":"drivebuddy.vehicle_telemetry.v1","mode":"shadow_only","appliedToVehicle":false,"available":false}""")
        assertTrue(CommaDiscovery.verified(200 to payload))
        assertFalse(CommaDiscovery.verified(401 to payload))
        payload.put("appliedToVehicle", true)
        assertFalse(CommaDiscovery.verified(200 to payload))
    }
}
