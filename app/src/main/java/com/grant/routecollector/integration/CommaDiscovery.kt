package com.grant.routecollector.integration

import android.content.Context
import android.net.ConnectivityManager
import android.security.NetworkSecurityPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.Collections

/** Read-only discovery for an explicitly trusted phone-hosted hotspot. */
internal object CommaDiscovery {
    data class Result(val endpoint: String?, val status: String, val diagnostics: String = "")
    private const val port = 8765
    private const val path = "/v1/advisory"

    // Short retries while the hotspot and receiver are starting; bounded thereafter.
    internal fun retryDelayMs(consecutiveFailures: Int): Long = when (consecutiveFailures) {
        0 -> 15000L
        1 -> 2000L
        2 -> 4000L
        3 -> 8000L
        else -> 15000L
    }

    internal fun privateV4(host: String): Boolean {
        val p = host.split('.').map { it.toIntOrNull() ?: return false }
        return p.size == 4 && p.all { it in 0..255 } &&
            (p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168))
    }

    internal fun candidates(host: String, prefix: Int): List<String> {
        if (!privateV4(host) || prefix !in 24..30) return emptyList()
        val octets = host.split('.').map(String::toInt)
        val size = 1 shl (32 - prefix)
        val start = (octets.last() / size) * size
        val base = octets.take(3).joinToString(".")
        return (start + 1 until start + size - 1)
            .filter { it != octets.last() }.map { "$base.$it" }
    }

    internal fun configuredHost(endpoint: String): String? = runCatching {
        val u = URI(endpoint)
        u.host?.takeIf { u.scheme == "http" && u.port == port && u.path == path &&
            u.userInfo == null && u.query == null && u.fragment == null && privateV4(it) }
    }.getOrNull()

    internal fun hotspotInterfaceName(name: String): Boolean =
        name.matches(Regex("(?i)(wlan|swlan|softap|ap|wifi|wlp|wlan_ap|ap_br|br_ap|bridge|br)[a-z0-9_]*"))

    // Samsung can register its software WLAN hotspot as an Android-managed
    // network. Only that narrowly named interface may use the fallback; the
    // caller has explicitly enabled trusted phone-hotspot discovery.
    internal fun samsungManagedHotspot(name: String, managed: Boolean): Boolean =
        managed && name.matches(Regex("(?i)swlan[0-9]+"))

    internal fun eligibleInterface(name: String, up: Boolean, loopback: Boolean, managed: Boolean): Boolean =
        up && !loopback && hotspotInterfaceName(name) && (!managed || samsungManagedHotspot(name, managed))

    private data class HotspotScan(val peers: List<String>, val diagnostics: String)

    private fun hotspotPeers(context: Context): HotspotScan {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // Exclude Android-managed interfaces by default. Samsung software WLAN
        // may be listed here even when hosting the explicitly trusted hotspot.
        val upstream = cm.allNetworks.mapNotNull { network ->
            cm.getLinkProperties(network)?.interfaceName
        }.toSet()
        val notes = mutableListOf("Android-managed interfaces: " + upstream.sorted().joinToString().ifEmpty { "(none)" })
        val peers = mutableListOf<String>()
        val samsungFallback = mutableListOf<String>()
        val interfaces = NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty()
        for (iface in interfaces) {
            val managed = iface.name in upstream
            val eligible = eligibleInterface(iface.name, iface.isUp, iface.isLoopback, managed)
            val fallback = samsungManagedHotspot(iface.name, managed)
            val addresses = iface.interfaceAddresses.mapNotNull { a ->
                val addr = a.address as? Inet4Address ?: return@mapNotNull null
                val host = addr.hostAddress ?: return@mapNotNull null
                val prefix = a.networkPrefixLength.toInt()
                if (eligible) {
                    if (fallback) samsungFallback += candidates(host, prefix)
                    else peers += candidates(host, prefix)
                }
                "$host/$prefix"
            }
            notes += "${iface.name}: up=${iface.isUp}, upstream=${iface.name in upstream}, eligible=$eligible, IPv4=${addresses.joinToString().ifEmpty { "(none)" }}"
        }
        if (peers.isEmpty() && samsungFallback.isNotEmpty()) {
            notes += "Using Samsung managed software WLAN fallback (trusted hotspot)."
            peers += samsungFallback
        }
        val unique = peers.distinct()
        notes += "Candidate count: ${unique.size}"
        if (unique.size > 254) {
            notes += "Multiple or oversized hotspot ranges; no scan performed."
            return HotspotScan(emptyList(), notes.joinToString("\n"))
        }
        return HotspotScan(unique, notes.joinToString("\n"))
    }

    // Both the original release receiver and the newer telemetry receiver expose
    // this small, authenticated read-only endpoint, even when the car is asleep.
    internal const val identityPath = "/v1/blindspots"
    internal const val telemetryPath = "/v1/telemetry"

    internal data class Probe(val code: Int? = null, val body: JSONObject? = null, val failure: String? = null) {
        val response: Pair<Int, JSONObject>? get() = if (code != null && body != null) code to body else null
        val detail: String get() = listOfNotNull(code?.let { "HTTP $it" }, failure).joinToString(" — ").ifEmpty { "No response" }
    }

    private fun request(host: String, apiPath: String, token: String?, timeout: Int): Probe {
        var status: Int? = null
        return try {
            val connection = URL("http://$host:$port$apiPath")
                .openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = timeout
                connection.readTimeout = timeout
                connection.setRequestProperty("Accept", "application/json")
                if (token != null) connection.setRequestProperty("X-DriveBuddy-Token", token)
                status = connection.responseCode
                if (status != 200 && status != 401) return Probe(code = status)
                val body = (if (status == 401) connection.errorStream else connection.inputStream)
                    ?.bufferedReader()?.use { reader ->
                        val chars = CharArray(16385)
                        var used = 0
                        while (used < chars.size) {
                            val n = reader.read(chars, used, chars.size - used)
                            if (n < 0) break
                            used += n
                        }
                        if (used == chars.size) return Probe(status, failure = "Response too large")
                        String(chars, 0, used)
                    } ?: return Probe(status, failure = "Empty response")
                Probe(status, JSONObject(body))
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            // Never log request headers, token, raw body or exception messages.
            Probe(status, failure = e.javaClass.simpleName)
        }
    }

    internal fun receiverSignature(response: Pair<Int, JSONObject>?): Boolean =
        response?.let { (code, json) -> code == 401 &&
            json.optString("error") == "unauthorized" && json.opt("appliedToVehicle") == false } == true

    internal fun verified(response: Pair<Int, JSONObject>?, apiPath: String = telemetryPath): Boolean =
        response?.let { (code, json) -> code == 200 &&
            json.optString("schema") == (when (apiPath) {
                identityPath -> "drivebuddy.blindspot_status.v1"
                telemetryPath -> "drivebuddy.vehicle_telemetry.v1"
                else -> return false
            }) &&
            json.optString("mode") == "shadow_only" &&
            json.opt("appliedToVehicle") == false && json.opt("available") is Boolean } == true

    internal suspend fun discover(
        saved: String, endpoint: String, token: String, peers: List<String>,
        diagnostics: String, auto: Boolean,
        probe: (String, String, String?, Int) -> Probe = ::request
    ): Result {
        val notes = mutableListOf<String>()
        if (diagnostics.isNotBlank()) notes += diagnostics
        fun result(url: String?, status: String) = Result(url, status, notes.joinToString("\n"))
        // Identify a receiver without a token; try the newer telemetry path only
        // when the stable identity endpoint is explicitly unsupported.
        fun identify(ip: String, timeout: Int): Pair<String, Probe> {
            val identity = probe(ip, identityPath, null, timeout)
            return if (identity.code == 404) {
                val telemetry = probe(ip, telemetryPath, null, timeout)
                telemetryPath to telemetry.copy(failure = listOfNotNull("identity endpoint HTTP 404", telemetry.failure).joinToString("; "))
            } else identityPath to identity
        }
        fun authenticate(ip: String, apiPath: String): Boolean {
            val auth = probe(ip, apiPath, token, 2000)
            val valid = verified(auth.response, apiPath)
            notes += "$ip $apiPath token verification: ${auth.detail}; shadow schema valid=$valid"
            return valid
        }
        if (!auto || saved in peers) {
            val (apiPath, response) = identify(saved, 2000)
            notes += "Saved $saved $apiPath (no token): ${response.detail}; receiver signature=${receiverSignature(response.response)}"
            if (receiverSignature(response.response)) {
                if (authenticate(saved, apiPath)) {
                    return result(endpoint, "Connected: $saved (${if (auto) "saved address" else "manual address"})")
                }
                // Do not silently retarget if a receiver rejects authentication.
                return result(null, "Receiver at $saved; token or shadow schema verification failed.")
            }
            if (!auto) return result(null, "Manual receiver $saved not verified: ${response.detail}. No scan performed.")
        } else {
            notes += "Saved address outside trusted hotspot range; not probed."
        }
        if (peers.isEmpty()) return result(null, "No supported hotspot interface detected. Copy discovery diagnostics or use the manual URL.")

        // Probe only the bounded trusted-hotspot range, without a token.
        val matches = mutableListOf<Pair<String, String>>()
        val outcomes = mutableMapOf<String, Int>()
        for (batch in peers.filter { it != saved }.chunked(24)) {
            val results = coroutineScope {
                batch.map { ip -> async { ip to identify(ip, 650) } }.awaitAll()
            }
            for ((ip, identified) in results) {
                val (apiPath, response) = identified
                outcomes[response.detail] = (outcomes[response.detail] ?: 0) + 1
                if (receiverSignature(response.response)) matches += ip to apiPath
            }
            if (matches.size > 1) break
        }
        notes += "Scan results (no token): " + outcomes.entries.sortedByDescending { it.value }
            .joinToString { "${it.key}: ${it.value}" }.ifEmpty { "No other candidates" }
        if (matches.size != 1) return result(null,
            if (matches.isEmpty()) "No receiver signature on trusted hotspot; see saved-address and scan diagnostics."
            else "Multiple possible receivers; use manual URL.")
        val (found, apiPath) = matches.single()
        if (!authenticate(found, apiPath))
            return result(null, "Possible receiver at $found; token or shadow schema verification failed.")
        return result("http://$found:$port$path", "Connected: $found (auto-discovered)")
    }

    suspend fun find(context: Context, endpoint: String, token: String, auto: Boolean = true): Result = withContext(Dispatchers.IO) {
        val saved = configuredHost(endpoint) ?: return@withContext Result(null, "Enter a local HTTP receiver URL on port 8765.")
        if (token.length < 16) return@withContext Result(null, "Enter the receiver token.")
        if (!NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(saved))
            return@withContext Result(null, "Android network policy blocks HTTP for the saved receiver.")
        // Manual mode uses only the explicitly entered address, without scanning
        // or requiring hotspot interface enumeration.
        val scan = if (!auto) HotspotScan(emptyList(), "Manual mode: no subnet scan.")
        else runCatching { hotspotPeers(context) }.getOrElse {
            HotspotScan(emptyList(), "Interface enumeration failed: ${it.javaClass.simpleName}")
        }
        discover(saved, endpoint, token, scan.peers, scan.diagnostics, auto)
    }
}
