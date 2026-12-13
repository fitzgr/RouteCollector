package com.grant.routecollector.integration

import android.content.Context
import android.net.ConnectivityManager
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

    private fun request(host: String, token: String?, timeout: Int): Pair<Int, JSONObject>? = runCatching {
        val connection = URL("http://$host:$port/v1/telemetry")
            .openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            connection.setRequestProperty("Accept", "application/json")
            if (token != null) connection.setRequestProperty("X-DriveBuddy-Token", token)
            val code = connection.responseCode
            if (code != 200 && code != 401) return@runCatching null
            val body = (if (code == 401) connection.errorStream else connection.inputStream)
                ?.bufferedReader()?.use { reader ->
                    val chars = CharArray(16385)
                    var used = 0
                    while (used < chars.size) {
                        val n = reader.read(chars, used, chars.size - used)
                        if (n < 0) break
                        used += n
                    }
                    if (used == chars.size) return@runCatching null
                    String(chars, 0, used)
                } ?: return@runCatching null
            code to JSONObject(body)
        } finally { connection.disconnect() }
    }.getOrNull()

    internal fun receiverSignature(response: Pair<Int, JSONObject>?): Boolean =
        response?.let { (code, json) -> code == 401 &&
            json.optString("error") == "unauthorized" && json.opt("appliedToVehicle") == false } == true

    internal fun verified(response: Pair<Int, JSONObject>?): Boolean =
        response?.let { (code, json) -> code == 200 &&
            json.optString("schema") == "drivebuddy.vehicle_telemetry.v1" &&
            json.optString("mode") == "shadow_only" &&
            json.opt("appliedToVehicle") == false && json.opt("available") is Boolean } == true

    suspend fun find(context: Context, endpoint: String, token: String): Result = withContext(Dispatchers.IO) {
        val saved = configuredHost(endpoint) ?: return@withContext Result(null, "Enter a local HTTP receiver URL on port 8765.")
        if (token.length < 16) return@withContext Result(null, "Enter the receiver token.")
        val scan = runCatching { hotspotPeers(context) }.getOrElse {
            HotspotScan(emptyList(), "Interface enumeration failed: ${it.javaClass.simpleName}")
        }
        val peers = scan.peers
        if (peers.isEmpty()) return@withContext Result(null, "No supported hotspot interface detected. Copy discovery diagnostics or use the manual URL.", scan.diagnostics)
        if (saved in peers && receiverSignature(request(saved, null, 1000))) {
            if (verified(request(saved, token, 1500))) {
                return@withContext Result(endpoint, "Connected: $saved (saved address)", scan.diagnostics)
            }
            // An identifiable receiver with failed authentication must not silently retarget.
            return@withContext Result(null, "Receiver at $saved; token or schema verification failed.", scan.diagnostics)
        }
        // Probe without the token first; only authenticate a single matching candidate.
        val matches = mutableListOf<String>()
        for (batch in peers.chunked(24)) {
            matches += coroutineScope {
                batch.map { ip -> async {
                    ip.takeIf { receiverSignature(request(it, null, 500)) }
                } }.awaitAll().filterNotNull()
            }
            if (matches.size > 1) break
        }
        if (matches.size != 1) return@withContext Result(null,
            if (matches.isEmpty()) "Hotspot detected; waiting for Comma Wi-Fi or receiver startup. Retrying automatically."
            else "Multiple possible receivers; use manual URL.", scan.diagnostics)
        val found = matches.single()
        if (!verified(request(found, token, 1200)))
            return@withContext Result(null, "Possible receiver at $found; token or schema verification failed.", scan.diagnostics)
        Result("http://$found:$port$path", "Connected: $found (auto-discovered)", scan.diagnostics)
    }
}
