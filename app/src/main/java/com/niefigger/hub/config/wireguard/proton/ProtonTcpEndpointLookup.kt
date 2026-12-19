package com.niefigger.hub.config.wireguard.proton

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

/** S14 only. No profile credentials leave the device; no third-party API access is assumed. */
internal class ProtonTcpEndpointLookup(
    private val request: (ApiHost, String, String, Session?) -> Reply = ::httpsRequest,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    enum class ApiHost(val base: String) {
        PRIMARY("https://vpn-api.proton.me/"), LEGACY("https://api.protonvpn.ch/")
    }
    internal class Session(val uid: String, val token: String) {
        override fun toString() = "GuestSession(redacted)"
    }
    internal class Reply(val http: Int, val json: JSONObject) {
        override fun toString() = "ApiReply(redacted)"
    }
    enum class Status { FOUND, PORTS_UNAVAILABLE, NO_MATCH, AMBIGUOUS, OFFLINE, INVALID, ACCESS_DENIED, GUEST_REJECTED_2064, UNAVAILABLE }
    enum class Stage { INPUT, CACHE, GUEST, CATALOG, MATCH, PORTS, FINISH }
    enum class Kind { OK, DNS, TLS, TIMEOUT, NETWORK, HTTP, API, JSON, SCHEMA, LIMIT }
    data class Trace(val stage: Stage, val apiHost: ApiHost? = null, val kind: Kind = Kind.OK,
                     val http: Int? = null, val api: Int? = null, val ms: Long? = null,
                     val status: Status? = null) {
        fun line(): String = buildString {
            append("stage=").append(stage.name)
            apiHost?.let { append(" host=").append(it.name) }
            append(" kind=").append(kind.name)
            http?.takeIf { it in 100..599 }?.let { append(" http=").append(it) }
            api?.takeIf { it in 0..999999 }?.let { append(" api=").append(it) }
            ms?.let { append(" ms=").append(it.coerceAtLeast(0)) }
            status?.let { append(" result=").append(it.name) }
        }
    }
    data class Result(val status: Status, val host: String? = null, val ports: List<Int> = emptyList(),
                      val cached: Boolean = false, val trace: List<Trace> = emptyList())
    internal class Failure(val kind: Kind, val http: Int? = null, val api: Int? = null) : Exception(kind.name)
    private data class CacheKey(val host: String, val peer: String)
    private data class Cached(val at: Long, val result: Result)
    private val cache = linkedMapOf<CacheKey, Cached>()

    @Synchronized
    fun lookup(host: String, publicKey: String): Result {
        val trace = mutableListOf<Trace>()
        fun finish(result: Result): Result = result.copy(trace = trace + Trace(Stage.FINISH, status = result.status))
        if (!ipv4(host) || !publicKey.matches(Regex("[A-Za-z0-9+/]{43}="))) {
            trace += Trace(Stage.INPUT, kind = Kind.SCHEMA)
            return finish(Result(Status.INVALID))
        }
        val key = CacheKey(host, publicKey)
        val at = nowMs()
        cache[key]?.let {
            if (at >= it.at && at - it.at < TTL_MS) {
                trace += Trace(Stage.CACHE)
                return finish(it.result.copy(cached = true))
            }
            cache.remove(key)
        }
        for (apiHost in ApiHost.entries) {
            try {
                val session = checked(trace, apiHost, Stage.GUEST, "POST", "auth/v4/sessions", null) { guest ->
                    val uid = guest.opt("UID") as? String ?: throw Failure(Kind.SCHEMA)
                    val token = guest.opt("AccessToken") as? String ?: throw Failure(Kind.SCHEMA)
                    if (uid.length !in 1..4096 || token.length !in 1..16384 ||
                        uid.any { it.code !in 33..126 } || token.any { it.code !in 33..126 } ||
                        (!guest.isNull("TokenType") && (guest.opt("TokenType") as? String)?.equals("Bearer", ignoreCase = true) != true))
                        throw Failure(Kind.SCHEMA)
                    Session(uid, token)
                }
                val result = checked(trace, apiHost, Stage.CATALOG, "GET", LOGICALS, session) { root ->
                    match(root, host, publicKey)
                }
                trace += Trace(Stage.MATCH, apiHost, status = result.status)
                val resolved = if (result.status == Status.PORTS_UNAVAILABLE) {
                    val ports = try {
                        checked(trace, apiHost, Stage.PORTS, "GET", "vpn/v2/clientconfig", session, ::defaultPorts)
                    } catch (_: Failure) { emptyList() }
                    if (ports.isEmpty()) result else result.copy(status = Status.FOUND, ports = ports)
                } else result
                if (resolved.status == Status.FOUND) {
                    if (cache.size >= 32) cache.remove(cache.keys.first())
                    cache[key] = Cached(nowMs(), resolved)
                }
                return finish(resolved)
            } catch (failure: Failure) {
                // Do not retry authorization, rate-limit, challenge, TLS or invalid payload failures
                // against another host. The previous guest token is never reused across domains.
                // 2064 is not documented in upstream ResponseCodes. Report the observed guest
                // rejection without guessing its cause or treating it as a credential error.
                if (failure.api == 2064 && trace.lastOrNull()?.stage == Stage.GUEST) {
                    return finish(Result(Status.GUEST_REJECTED_2064))
                }
                val retryable = failure.kind in setOf(Kind.DNS, Kind.TIMEOUT, Kind.NETWORK) ||
                    (failure.kind == Kind.HTTP && failure.http?.let { it in 500..599 } == true)
                if (apiHost == ApiHost.PRIMARY && retryable) continue
                val denied = failure.http?.let { it in setOf(401, 403, 422) } == true || failure.kind == Kind.API
                return finish(Result(if (denied) Status.ACCESS_DENIED else Status.UNAVAILABLE))
            }
        }
        return finish(Result(Status.UNAVAILABLE))
    }

    private fun <T> checked(trace: MutableList<Trace>, apiHost: ApiHost, stage: Stage,
                            method: String, path: String, session: Session?, parse: (JSONObject) -> T): T {
        val start = nowMs()
        var http: Int? = null
        var code: Int? = null
        try {
            val reply = request(apiHost, method, path, session)
            http = reply.http
            code = integer(reply.json.opt("Code"))
            if (reply.http !in 200..299) throw Failure(Kind.HTTP, http, code)
            if (!reply.json.isNull("Code") && code != 1000) throw Failure(Kind.API, http, code)
            val value = parse(reply.json)
            trace += Trace(stage, apiHost, Kind.OK, http, code, nowMs() - start)
            return value
        } catch (error: Exception) {
            val failure = when (error) {
                is Failure -> error
                is UnknownHostException -> Failure(Kind.DNS)
                is SSLException -> Failure(Kind.TLS)
                is SocketTimeoutException -> Failure(Kind.TIMEOUT)
                is JSONException, is IllegalArgumentException -> Failure(Kind.SCHEMA)
                is IOException -> Failure(Kind.NETWORK)
                else -> Failure(Kind.SCHEMA)
            }
            trace += Trace(stage, apiHost, failure.kind, failure.http ?: http,
                failure.api ?: code, nowMs() - start)
            throw failure
        }
    }

    companion object {
        internal const val LOGICALS = "vpn/v2/logicals?WithEntriesForProtocols=WireGuardUDP%2CWireGuardTCP&WithState=true&SecureCoreFilter=all"
        internal const val GUEST_BODY = "{\"Payload\":{}}"
        private const val TTL_MS = 15 * 60 * 1000L
        private const val MAX_BYTES = 32 * 1024 * 1024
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

        internal fun defaultPorts(config: JSONObject): List<Int> {
            val defaults = config.optJSONObject("DefaultPorts") ?: return emptyList()
            val wg = defaults.optJSONObject("WireGuard") ?: return emptyList()
            if (wg.isNull("TCP")) return emptyList()
            return ports(wg.getJSONArray("TCP"))
        }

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


        private fun readBody(input: java.io.InputStream, max: Int): String {
            return input.use {
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                val deadline = System.nanoTime() + 30_000_000_000L
                while (true) {
                    val n = it.read(buffer)
                    if (n < 0) break
                    if (output.size() > max - n || System.nanoTime() >= deadline) throw Failure(Kind.LIMIT)
                    output.write(buffer, 0, n)
                }
                output.toString("UTF-8")
            }
        }

        private fun httpsRequest(host: ApiHost, method: String, path: String, session: Session?): Reply {
            val connection = URL(host.base + path).openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5000
                connection.readTimeout = 15000
                connection.requestMethod = method
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("x-pm-apiversion", "3")
                connection.setRequestProperty("x-pm-locale", Locale.getDefault().toLanguageTag())
                // Self-identify. The official Android SDK adds a genuine device challenge frame;
                // this independent client sends only the JSON envelope, with no fabricated frame.
                connection.setRequestProperty("User-Agent", "NieFiggerHub/S14.3")
                connection.setRequestProperty("x-pm-appversion", "niefigger-hub@1.0.0")
                session?.let {
                    connection.setRequestProperty("x-pm-uid", it.uid)
                    connection.setRequestProperty("Authorization", "Bearer " + it.token)
                }
                if (method == "POST") {
                    val body = GUEST_BODY.toByteArray(Charsets.UTF_8)
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                if (status !in 200..299) {
                    val api = try {
                        connection.errorStream?.let { integer(JSONObject(readBody(it, 16384)).opt("Code")) }
                    } catch (_: Exception) { null }
                    throw Failure(Kind.HTTP, status, api)
                }
                val body = try {
                    readBody(connection.inputStream, MAX_BYTES)
                } catch (failure: Failure) {
                    throw Failure(failure.kind, status)
                }
                val json = try { JSONObject(body) } catch (_: JSONException) { throw Failure(Kind.JSON, status) }
                return Reply(status, json)
            } finally {
                connection.disconnect()
            }
        }
    }
}
