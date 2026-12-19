package com.niefigger.hub.config.wireguard.proton

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * S14.2 only: official client metadata, not a public/guaranteed third-party API.
 * No profile credentials leave the device. Guest tokens are transient and never logged.
 * v2 logical online status is binary; this resolver verifies endpoint identity, not live availability.
 */
internal class ProtonTcpEndpointLookup(
    private val request: (String, String, Session?) -> JSONObject = ::httpsRequest,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    internal class Session(val uid: String, val token: String) {
        override fun toString() = "GuestSession(redacted)"
    }
    enum class Status { FOUND, PORTS_UNAVAILABLE, NO_MATCH, AMBIGUOUS, OFFLINE, INVALID, ACCESS_DENIED, UNAVAILABLE }
    data class Result(val status: Status, val host: String? = null, val ports: List<Int> = emptyList(), val cached: Boolean = false)
    private data class CacheKey(val host: String, val peer: String)
    private data class Cached(val at: Long, val result: Result)
    private val cache = linkedMapOf<CacheKey, Cached>()

    @Synchronized
    fun lookup(host: String, publicKey: String): Result {
        if (!ipv4(host) || !publicKey.matches(Regex("[A-Za-z0-9+/]{43}="))) return Result(Status.INVALID)
        val key = CacheKey(host, publicKey)
        val at = nowMs()
        cache[key]?.let {
            if (at >= it.at && at - it.at < TTL_MS) return it.result.copy(cached = true)
            cache.remove(key)
        }
        return try {
            val guest = request("POST", "auth/v4/sessions", null)
            val uid = guest.getString("UID")
            val token = guest.getString("AccessToken")
            require(uid.length in 1..4096 && token.length in 1..16384 &&
                uid.all { it.code in 33..126 } && token.all { it.code in 33..126 })
            val session = Session(uid, token)
            val result = match(request("GET", LOGICALS, session), host, publicKey)
            val resolved = if (result.status == Status.PORTS_UNAVAILABLE) {
                // API entry has no port list; only the official client-config TCP list is a fallback.
                val ports = try {
                    defaultPorts(request("GET", "vpn/v2/clientconfig", session))
                } catch (_: Exception) { emptyList() }
                if (ports.isEmpty()) result else result.copy(status = Status.FOUND, ports = ports)
            } else result
            if (resolved.status == Status.FOUND) {
                if (cache.size >= 32) cache.remove(cache.keys.first())
                cache[key] = Cached(nowMs(), resolved)
            }
            resolved
        } catch (_: AccessDenied) {
            Result(Status.ACCESS_DENIED)
        } catch (_: Exception) {
            Result(Status.UNAVAILABLE)
        }
    }

    companion object {
        internal const val LOGICALS = "vpn/v2/logicals?WithEntriesForProtocols=WireGuardUDP%2CWireGuardTCP&WithState=true&SecureCoreFilter=all"
        private const val TTL_MS = 15 * 60 * 1000L
        private const val MAX_BYTES = 32 * 1024 * 1024
        private const val BASE = "https://vpn-api.proton.me/"
        private class AccessDenied : Exception()

        private fun ipv4(value: String): Boolean =
            value.matches(Regex("[0-9.]+")) && value.split('.').size == 4 &&
                ProtonNativeExporter.validManualTcpEndpoint(value, 1)

        private fun integer(value: Any?): Int? {
            val n = value as? Number ?: return null
            return n.toInt().takeIf { n.toDouble() == it.toDouble() }
        }

        private fun ports(array: JSONArray): List<Int> {
            require(array.length() <= 65535)
            return List(array.length()) { index ->
                integer(array.opt(index))?.takeIf { it in 1..65535 }
                    ?: throw IllegalArgumentException("Invalid TCP port metadata")
            }.distinct()
        }

        internal fun defaultPorts(config: JSONObject): List<Int> =
            config.optJSONObject("DefaultPorts")?.optJSONObject("WireGuard")
                ?.optJSONArray("TCP")?.let(::ports).orEmpty()

        internal fun match(root: JSONObject, host: String, key: String): Result {
            if (!ipv4(host)) return Result(Status.INVALID)
            val logicals = root.getJSONArray("LogicalServers")
            require(logicals.length() <= 50000)
            val matches = mutableListOf<Result>()
            var physicalCount = 0
            for (i in 0 until logicals.length()) {
                val logical = logicals.getJSONObject(i)
                val servers = logical.getJSONArray("Servers")
                physicalCount += servers.length()
                require(physicalCount <= 100000)
                for (j in 0 until servers.length()) {
                    val server = servers.getJSONObject(j)
                    if (server.opt("X25519PublicKey") != key) continue
                    val entries = server.optJSONObject("EntryPerProtocol")
                    val udp = entries?.optJSONObject("WireGuardUDP")
                    if (server.opt("EntryIP") != host && udp?.opt("IPv4") != host) continue
                    // A missing logical Status is normal with v2. Never claim that the server is online.
                    if ((!logical.isNull("Status") && integer(logical.opt("Status")) != 1) ||
                        (!server.isNull("Status") && integer(server.opt("Status")) != 1)) {
                        matches += Result(Status.OFFLINE)
                        continue
                    }
                    val tcp = entries?.optJSONObject("WireGuardTCP")
                    val address = tcp?.opt("IPv4") as? String
                    if (tcp == null || address == null || !ipv4(address)) {
                        matches += Result(Status.INVALID)
                        continue
                    }
                    val portList = if (tcp.isNull("Ports")) null else
                        tcp.optJSONArray("Ports")?.let { ports(it) }
                            ?: throw IllegalArgumentException("Invalid TCP ports")
                    matches += when {
                        portList == null -> Result(Status.PORTS_UNAVAILABLE, address)
                        portList.isEmpty() -> Result(Status.INVALID)
                        else -> Result(Status.FOUND, address, portList)
                    }
                }
            }
            return when (matches.distinct().size) {
                0 -> Result(Status.NO_MATCH)
                1 -> matches.first()
                else -> Result(Status.AMBIGUOUS)
            }
        }

        private fun httpsRequest(method: String, path: String, session: Session?): JSONObject {
            val connection = URL(BASE + path).openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5000
                connection.readTimeout = 15000
                connection.requestMethod = method
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("x-pm-apiversion", "3")
                // Identify this independently developed client; never impersonate the official app.
                connection.setRequestProperty("User-Agent", "NieFiggerHub/S14.2")
                connection.setRequestProperty("x-pm-appversion", "niefigger-hub@1.0.0")
                session?.let {
                    connection.setRequestProperty("x-pm-uid", it.uid)
                    connection.setRequestProperty("Authorization", "Bearer " + it.token)
                }
                if (method == "POST") {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(0)
                    connection.outputStream.use { }
                }
                val status = connection.responseCode
                if (status == 401 || status == 403 || status == 422) throw AccessDenied()
                require(status in 200..299)
                val body = connection.inputStream.use { input ->
                    val result = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    val deadline = System.nanoTime() + 30_000_000_000L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        require(result.size() <= MAX_BYTES - n && System.nanoTime() < deadline)
                        result.write(buffer, 0, n)
                    }
                    result.toString("UTF-8")
                }
                val json = JSONObject(body)
                if (!json.isNull("Code") && integer(json.opt("Code")) != 1000) throw AccessDenied()
                return json
            } finally {
                connection.disconnect()
            }
        }
    }
}
