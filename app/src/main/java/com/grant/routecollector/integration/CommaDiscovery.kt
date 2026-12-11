package com.grant.routecollector.integration

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
    data class Result(val endpoint: String?, val status: String)
    private const val port = 8765
    private const val path = "/v1/advisory"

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

    private fun hotspotPeers(context: Context): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // Do not enumerate a connected Wi-Fi client's LAN, VPN, or cellular interfaces.
        val wifiClients = cm.allNetworks.mapNotNull { network ->
            if (cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
                cm.getLinkProperties(network)?.interfaceName else null
        }.toSet()
        return Collections.list(NetworkInterface.getNetworkInterfaces()).filter {
            it.isUp && !it.isLoopback && it.name !in wifiClients &&
                it.name.matches(Regex("(?i)(wlan|swlan|softap|ap|wifi|wlp)[a-z0-9_]*"))
        }.flatMap { iface ->
            iface.interfaceAddresses.flatMap address@ { a ->
                val addr = a.address as? Inet4Address ?: return@address emptyList()
                candidates(addr.hostAddress ?: "", a.networkPrefixLength.toInt())
            }
        }.distinct().take(254)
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
        val peers = runCatching { hotspotPeers(context) }.getOrDefault(emptyList())
        if (peers.isEmpty()) return@withContext Result(null, "No supported hotspot interface detected. Check Mobile Hotspot or use the manual URL.")
        if (saved in peers && receiverSignature(request(saved, null, 600)) &&
            verified(request(saved, token, 1000))) {
            return@withContext Result(endpoint, "Connected: $saved (saved address)")
        }
        // Probe without the token first; only authenticate a single matching candidate.
        val matches = mutableListOf<String>()
        for (batch in peers.filter { it != saved }.chunked(24)) {
            matches += coroutineScope {
                batch.map { ip -> async {
                    ip.takeIf { receiverSignature(request(it, null, 300)) }
                } }.awaitAll().filterNotNull()
            }
            if (matches.size > 1) break
        }
        if (matches.size != 1) return@withContext Result(null,
            if (matches.isEmpty()) "Hotspot detected; receiver not found. Check Comma Wi-Fi."
            else "Multiple possible receivers; use manual URL.")
        val found = matches.single()
        if (!verified(request(found, token, 1200)))
            return@withContext Result(null, "Possible receiver at $found; token or schema verification failed.")
        Result("http://$found:$port$path", "Connected: $found (auto-discovered)")
    }
}
