package com.grant.routecollector.integration

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test

class DriveBuddyIntegrationTest {
    @Test
    fun comparesInstalledVersionToValidManifest() {
        val manifest = DriveBuddyUpdater.parseManifest(
            """{"versionCode":42,"versionName":"0.1.42","apkUrl":"https://example.com/update.apk","changes":["Fix"]}"""
        )
        assertEquals("New GitHub build available: 0.1.42 (build 42)", manifest.comparison(41))
        assertEquals("Installed build 42 matches GitHub build 42.", manifest.comparison(42))
        assertEquals("Installed build 43 is newer than GitHub build 42.", manifest.comparison(43))
        assertEquals(listOf("Fix"), manifest.changes)
    }

    @Test(expected = JSONException::class)
    fun rejectsManifestWithMissingVersion() {
        DriveBuddyUpdater.parseManifest("""{"apkUrl":"https://example.com/update.apk"}""")
    }

    @Test(expected = JSONException::class)
    fun rejectsInvalidApkUrl() {
        DriveBuddyUpdater.parseManifest("""{"versionCode":42,"apkUrl":"file:///update.apk"}""")
    }

    @Test
    fun validatesTelemetryFreshnessAndUnavailableFlag() {
        val client = DriveBuddyShadowClient("http://localhost/v1/advisory", "test-token-123456")
        val sample = requireNotNull(client.parseTelemetry(
            """{"available":true,"capturedAtMs":10000,"signals":{"speedKph":42,"leftBlindspot":false,"gear":null}}"""
        ))
        assertEquals(mapOf("speedKph" to "42", "leftBlindspot" to "false"), sample.fields)
        assertTrue(sample.isFresh(12_500))
        assertFalse(sample.isFresh(12_501))
        assertFalse(sample.isFresh(7_499))
        assertNull(client.parseTelemetry("""{"available":false,"capturedAtMs":null}"""))
    }

    @Test
    fun requestsAuthenticatedTelemetryAndReportsMissingEndpoint() {
        val token = "test-token-123456"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/telemetry") { request ->
            val authenticated = request.requestMethod == "GET" &&
                request.requestHeaders.getFirst("X-DriveBuddy-Token") == token
            request.sendResponseHeaders(if (authenticated) 404 else 401, -1)
            request.close()
        }
        server.start()
        try {
            val client = DriveBuddyShadowClient("http://127.0.0.1:${server.address.port}/v1/advisory", token)
            val error = assertThrows(IllegalStateException::class.java) { client.readTelemetry() }
            assertEquals("HTTP 404", error.message)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun retriesWithCappedBackoffAndResetsOnRecovery() {
        val backoff = ReceiverBackoff(500)
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 8000L), List(5) { backoff.nextDelay(false) })
        assertEquals(500L, backoff.nextDelay(true))
        assertEquals(1000L, backoff.nextDelay(false))
    }
}
