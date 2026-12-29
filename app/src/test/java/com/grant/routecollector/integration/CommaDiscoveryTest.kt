package com.grant.routecollector.integration

import kotlinx.coroutines.runBlocking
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

    private val saved = "10.86.96.59"
    private val endpoint = "http://$saved:8765/v1/advisory"
    private val token = "test-token-123456789"
    private val signature = CommaDiscovery.Probe(401, JSONObject("""{"error":"unauthorized","appliedToVehicle":false}"""))
    private fun identity(applied: Boolean = false) = CommaDiscovery.Probe(200,
        JSONObject("""{"schema":"drivebuddy.blindspot_status.v1","mode":"shadow_only","appliedToVehicle":$applied,"available":false}"""))

    @Test fun savedReceiverWithLegacyEndpointsConnectsWithoutScanningEvenWhenCarAsleep() = runBlocking {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val result = CommaDiscovery.discover(saved, endpoint, token,
            CommaDiscovery.candidates("10.86.96.45", 24), "", true) { ip, path, auth, _ ->
            calls += Triple(ip, path, auth)
            if (auth == null) signature else identity()
        }
        assertEquals(endpoint, result.endpoint)
        assertEquals(listOf(Triple(saved, CommaDiscovery.identityPath, null),
            Triple(saved, CommaDiscovery.identityPath, token)), calls)
        assertTrue(result.diagnostics.contains("shadow schema valid=true"))
        assertFalse(result.diagnostics.contains(token))
    }

    @Test fun wrongTokenDoesNotScanOrRetarget() = runBlocking {
        val calls = mutableListOf<String>()
        val result = CommaDiscovery.discover(saved, endpoint, token, listOf(saved, "10.86.96.60"), "", true) { ip, _, _, _ ->
            calls += ip
            signature
        }
        assertNull(result.endpoint)
        assertEquals(listOf(saved, saved), calls)
        assertTrue(result.diagnostics.contains("HTTP 401"))
    }

    @Test fun manualModeNeverScansAndReportsFailure() = runBlocking {
        val calls = mutableListOf<String>()
        val result = CommaDiscovery.discover(saved, endpoint, token, listOf("10.86.96.60"), "", false) { ip, _, _, _ ->
            calls += ip
            CommaDiscovery.Probe(failure = "SocketTimeoutException")
        }
        assertNull(result.endpoint)
        assertEquals(listOf(saved), calls)
        assertTrue(result.status.contains("No scan performed"))
        assertTrue(result.diagnostics.contains("SocketTimeoutException"))
    }

    @Test fun manualAddressVerifiesWithoutHotspotEnumeration() = runBlocking {
        val result = CommaDiscovery.discover(saved, endpoint, token, emptyList(), "", false) { _, _, auth, _ ->
            if (auth == null) signature else identity()
        }
        assertEquals(endpoint, result.endpoint)
        assertTrue(result.status.contains("manual address"))
    }

    @Test fun rejectsNonShadowReceiverEvenWithValidSignature() = runBlocking {
        val result = CommaDiscovery.discover(saved, endpoint, token, listOf(saved), "", true) { _, _, auth, _ ->
            if (auth == null) signature else identity(applied = true)
        }
        assertNull(result.endpoint)
        assertTrue(result.diagnostics.contains("shadow schema valid=false"))
    }

    @Test fun fallbackSupportsTelemetryOnlyReceiverWithoutSendingTokenToUnsupportedPath() = runBlocking {
        val calls = mutableListOf<Pair<String, String?>>()
        val result = CommaDiscovery.discover(saved, endpoint, token, listOf(saved), "", true) { _, path, auth, _ ->
            calls += path to auth
            when {
                path == CommaDiscovery.identityPath -> CommaDiscovery.Probe(404)
                auth == null -> signature
                else -> CommaDiscovery.Probe(200, JSONObject("""{"schema":"drivebuddy.vehicle_telemetry.v1","mode":"shadow_only","appliedToVehicle":false,"available":false}"""))
            }
        }
        assertEquals(endpoint, result.endpoint)
        assertEquals(listOf(CommaDiscovery.identityPath to null, CommaDiscovery.telemetryPath to null,
            CommaDiscovery.telemetryPath to token), calls)
    }

    @Test fun changedAddressGetsTokenOnlyAfterUniqueUnauthenticatedMatch() = runBlocking {
        val other = "10.86.96.60"
        val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
        val result = CommaDiscovery.discover(saved, endpoint, token, listOf(saved, other, "10.86.96.61"), "", true) { ip, _, auth, _ ->
            calls += ip to auth
            when {
                ip != other -> CommaDiscovery.Probe(failure = "ConnectException")
                auth == null -> signature
                else -> identity()
            }
        }
        assertEquals("http://$other:8765/v1/advisory", result.endpoint)
        assertEquals(listOf(other to token), calls.filter { it.second != null })
        assertTrue(result.diagnostics.contains("ConnectException"))
    }

    @Test fun multipleReceiversNeverReceiveToken() = runBlocking {
        val result = CommaDiscovery.discover(saved, endpoint, token, listOf("10.86.96.60", "10.86.96.61"), "", true) { _, _, auth, _ ->
            assertNull(auth)
            signature
        }
        assertNull(result.endpoint)
        assertTrue(result.status.contains("Multiple"))
    }
}
