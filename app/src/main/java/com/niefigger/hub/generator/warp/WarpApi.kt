package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import kotlin.coroutines.CoroutineContext
import okhttp3.ConnectionPool
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import java.io.IOException
import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import okio.BufferedSink
import org.json.JSONObject
import org.json.JSONTokener
import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Phase
import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Step
import org.json.JSONException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** One immutable API policy per attempt, independent of proxy route and MASQUE tunnel HTTP. */
internal enum class WarpRegistrationHttp(val protocols: List<Protocol>) : CoroutineContext.Element {
    HTTP_1_1(listOf(Protocol.HTTP_1_1)),
    NEGOTIATE(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1));

    companion object Key : CoroutineContext.Key<WarpRegistrationHttp>
    override val key get() = Key
}

/** Blocking API transport. Call from an IO dispatcher. */
object WarpApi {
    sealed interface Connection {
        object Direct : Connection
        object LocalProxy : Connection
        data class CustomProxy(val host: String, val port: Int, val type: Proxy.Type) : Connection
    }

    internal const val HOST = "api.cloudflareclient.com"
    private const val DEFAULT_LOCAL_PROXY_PORT = 10808

    internal fun clientBuilder() = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)

    private val base by lazy { clientBuilder().build() }

    fun request(method: String, endpoint: String, body: JSONObject?, token: String?,
                connection: Connection, localProxyPort: Int = DEFAULT_LOCAL_PROXY_PORT): JSONObject {
        WarpRateLimit.shared.check()
        val client = client(connection, localProxyPort)
        return try {
            client.newCall(buildRequest(method, endpoint, body, token)).execute().use(::readResponse)
        } finally {
            client.connectionPool.evictAll()
        }
    }

    internal suspend fun register(
        connection: Connection, localProxyPort: Int = DEFAULT_LOCAL_PROXY_PORT,
        baseClient: OkHttpClient? = null, limits: WarpRateLimit = WarpRateLimit.shared
    ): WarpAccount = registerAccount(connection, localProxyPort, baseClient, limits) { session, client ->
        if (connection == Connection.Direct) {
            session.modern(client, allowSplit = true, WarpRegistration::registerModern)
        } else session.legacy(client)
    }

    /** MASQUE uses modern API hosts even when routed through a proxy. */
    internal suspend fun registerMasque(
        connection: Connection, localProxyPort: Int = DEFAULT_LOCAL_PROXY_PORT,
        baseClient: OkHttpClient? = null, limits: WarpRateLimit = WarpRateLimit.shared
    ): MasqueAccount = registerAccount(connection, localProxyPort, baseClient, limits) { session, client ->
        session.modern(client, connection == Connection.Direct, MasqueRegistration::register)
    }

    private suspend fun <T> registerAccount(
        connection: Connection, localProxyPort: Int, baseClient: OkHttpClient?, limits: WarpRateLimit,
        register: (RegistrationSession, OkHttpClient) -> T
    ): T = withContext(Dispatchers.IO) {
        val trace = coroutineContext[WarpRegistrationTrace] ?: WarpRegistrationTrace()
        val http = coroutineContext[WarpRegistrationHttp] ?: WarpRegistrationHttp.HTTP_1_1
        trace.prepare(connection)
        suspendCancellableCoroutine { continuation ->
            val calls = RegistrationCalls()
            continuation.invokeOnCancellation { calls.cancel() }
            try {
                calls.checkCancelled()
                limits.check()
                trace.phase = Phase.START
                val client = client(connection, localProxyPort, baseClient ?: base)
                val account = try {
                    register(RegistrationSession(calls, trace, limits, http), client)
                } finally {
                    client.connectionPool.evictAll()
                }
                calls.checkCancelled()
                trace.finish()
                continuation.resume(account)
            } catch (e: Exception) {
                trace.finish(e)
                continuation.resumeWithException(e)
            }
        }
    }

    /** A trace and cancellation scope are shared by the probes and mutations
     * of one attempt. Only the modern path can choose an API host. */
    internal class RegistrationSession(
        private val calls: RegistrationCalls,
        private val trace: WarpRegistrationTrace,
        private val limits: WarpRateLimit,
        private val http: WarpRegistrationHttp = WarpRegistrationHttp.HTTP_1_1
    ) {
        private fun probe(host: String, split: Boolean, request: () -> Int): Boolean {
            trace.begin(Step.GET, host, split)
            try {
                val status = request()
                val accepted = DpiProbe.acceptableStatus(status)
                trace.finish(if (accepted) null else IllegalStateException("Rejected API status"))
                return accepted
            } catch (e: Exception) {
                trace.finish(e)
                throw e
            }
        }

        fun probeLegacy(client: OkHttpClient): Boolean {
            limits.check()
            return probe(HOST, false) {
                val request = buildRequest("GET", "reg", null, null).newBuilder()
                    .header("Connection", "close").build()
                val builder = client.newBuilder().protocols(http.protocols).eventListener(RegistrationListener(trace))
                DpiProbe.status(calls, builder, request, limits, trace::response)
            }
        }

        fun legacy(client: OkHttpClient): WarpAccount =
            enroll(client, WarpApiHosts.Route(HOST, false), modern = false, WarpRegistration::register)

        fun <T> modern(
            client: OkHttpClient, allowSplit: Boolean,
            register: (WarpRegistrationTrace, (String, String, JSONObject?, String?) -> JSONObject) -> T
        ): T {
            // Restrict ALPN before even probing a host. No alternate protocol
            // or route may be selected in response to a failed mutation.
            val probeClient = client.newBuilder().protocols(http.protocols).build()
            fun checkHost(host: String, split: Boolean) {
                val accepted = probe(host, split) {
                    if (split) withTlsRelay(probeClient) { probeModern(it, calls, host, trace, limits) }
                    else probeModern(probeClient, calls, host, trace, limits)
                }
                check(accepted) { "Cloudflare API preflight rejected" }
            }
            val route = WarpApiHosts.selectRoute(calls::checkCancelled, limits::check,
                { host -> checkHost(host, false) }, if (allowSplit) ({ host -> checkHost(host, true) }) else null)
            // Pin host and route before creating the device. No fallback after POST.
            return if (route.split) withTlsRelay(client) { enroll(it, route, true, register) }
            else enroll(client, route, true, register)
        }

        private fun <T> enroll(
            client: OkHttpClient, route: WarpApiHosts.Route, modern: Boolean,
            register: (WarpRegistrationTrace, (String, String, JSONObject?, String?) -> JSONObject) -> T
        ): T {
            trace.begin(Step.POST, route.host, route.split)
            val listener = RegistrationListener(trace)
            val transport = client.newBuilder().protocols(http.protocols)
                .eventListener(listener)
                .addNetworkInterceptor { chain -> countBody(chain.proceed(chain.request()), trace) }
                .build()
            return register(trace) { method, endpoint, body, token ->
                if (method == "PATCH") {
                    trace.finish()
                    trace.begin(Step.PATCH, route.host, route.split)
                    // This pool belongs only to this registration. Release the
                    // completed POST before enrollment, keeping the selected
                    // host, route, TLS policy and credentials unchanged.
                    if (modern) transport.connectionPool.evictAll()
                }
                listener.requestStarted = false
                WarpRequestPolicy.execute(method, calls::checkCancelled, limits::check, onRetry = { failure ->
                    trace.finish(failure)
                    trace.begin(Step.PATCH, route.host, route.split)
                }, requestStarted = { listener.requestStarted }) {
                    trace.phase = Phase.SEND
                    val request = if (modern) buildModernRequest(route.host, method, endpoint, body, token)
                        else buildRequest(method, endpoint, body, token)
                    calls.execute(transport.newCall(request)) { response ->
                        readRegistrationResponse(response, trace, limits, calls)
                    }
                }
            }
        }
    }

    private class RegistrationListener(
        private val trace: WarpRegistrationTrace,
        private val negotiating: AtomicBoolean? = null
    ) : EventListener() {
        var requestStarted = false
        override fun dnsStart(call: Call, domainName: String) { trace.phase = Phase.DNS }
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            trace.phase = Phase.CONNECT
        }
        override fun secureConnectStart(call: Call) {
            negotiating?.set(true)
            trace.phase = Phase.TLS
        }
        override fun secureConnectEnd(call: Call, handshake: Handshake?) {
            negotiating?.set(false)
            trace.phase = Phase.SEND
        }
        override fun connectionAcquired(call: Call, connection: okhttp3.Connection) {
            trace.apiHttp = connection.protocol()
        }
        override fun requestHeadersStart(call: Call) {
            // From here on even a header timeout is an ambiguous mutation.
            requestStarted = true
            trace.phase = Phase.SEND
        }
        override fun requestHeadersEnd(call: Call, request: Request) {
            if (request.body == null) trace.phase = Phase.HEADERS
        }
        override fun requestBodyEnd(call: Call, byteCount: Long) { trace.phase = Phase.HEADERS }
        override fun responseHeadersStart(call: Call) { trace.phase = Phase.HEADERS }
    }

    private fun <T> withTlsRelay(client: OkHttpClient, operation: (OkHttpClient) -> T): T =
        WarpTlsRelayFactory().use { factory ->
            // OkHttp 4.12 uses sequential connection attempts; no 5.x fastFallback API is needed.
            val relayClient = client.newBuilder()
                .socketFactory(factory).connectionPool(ConnectionPool()).build()
            try {
                operation(relayClient)
            } finally {
                relayClient.connectionPool.evictAll()
            }
        }

    private fun probeModern(client: OkHttpClient, calls: RegistrationCalls, host: String,
                            trace: WarpRegistrationTrace, limits: WarpRateLimit): Int {
        val negotiating = AtomicBoolean(false)
        val pool = ConnectionPool()
        val builder = client.newBuilder()
            .connectionPool(pool)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .eventListener(RegistrationListener(trace, negotiating))
        try {
            val request = buildModernRequest(host, "GET", "reg", null, null)
            return DpiProbe.status(calls, builder, request, limits, trace::response)
        } catch (e: IOException) {
            calls.checkCancelled()
            // Do not classify certificate failures or generic SSL failures as network filtering.
            if (negotiating.get() && (e is SocketTimeoutException || e is SocketException || e is EOFException))
                throw WarpApiHosts.TlsProbeFailure(e)
            throw e
        } finally {
            pool.evictAll()
        }
    }

    private fun client(connection: Connection, localProxyPort: Int, template: OkHttpClient = base): OkHttpClient {
        val proxy = when (connection) {
            Connection.Direct -> Proxy.NO_PROXY
            Connection.LocalProxy -> Proxy(Proxy.Type.SOCKS,
                InetSocketAddress("127.0.0.1", localProxyPort))
            is Connection.CustomProxy -> {
                require(connection.type == Proxy.Type.HTTP || connection.type == Proxy.Type.SOCKS)
                require(connection.host.isNotBlank() && connection.port in 1..65535)
                Proxy(connection.type, InetSocketAddress.createUnresolved(connection.host, connection.port))
            }
        }
        // Reuse TLS setup, but never share idle sockets across registrations.
        return template.newBuilder().proxy(proxy).connectionPool(ConnectionPool()).build()
    }

    internal fun buildRequest(method: String, endpoint: String, body: JSONObject?, token: String?): Request {
        require(method in setOf("POST", "PATCH", "GET"))
        require(endpoint.matches(Regex("reg(/[A-Za-z0-9_-]+)?")))
        val payload = if (method == "GET") null else
            (body?.toString() ?: "{}").toRequestBody("application/json".toMediaType())
        // Keep automatic HTTP follow-ups (including 503 Retry-After: 0)
        // outside device mutations. A permitted PATCH retry rebuilds its body.
        val oneShot = method == "POST" || (method == "PATCH" && body?.opt("tunnel_type") == "masque")
        val requestBody = if (oneShot) object : RequestBody() {
            private val delegate = requireNotNull(payload)
            override fun contentType() = delegate.contentType()
            override fun contentLength() = delegate.contentLength()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
        } else payload
        val request = Request.Builder()
            .url("https://$HOST/v0i1909051800/$endpoint")
            .header("User-Agent", "CloudflareWarp/1.0")
            .method(method, requestBody)
        if (!token.isNullOrEmpty()) request.header("Authorization", "Bearer $token")
        return request.build()
    }

    internal fun buildModernRequest(host: String, method: String, endpoint: String,
                                    body: JSONObject?, token: String?): Request {
        require(host in WarpApiHosts.ordered)
        return buildRequest(method, endpoint, body, token).newBuilder()
            .url("https://$host/v0a2158/$endpoint")
            .header("User-Agent", "okhttp/3.12.1")
            .header("CF-Client-Version", "a-7.21-0721")
            .build()
    }

    internal fun checkRateLimit(response: Response, log: (String) -> Unit = {}) {
        WarpRateLimit.shared.rejectIfLimited(response.code, response.header("Retry-After"), response.request.method, log)
    }

    internal fun checkStatus(response: Response, log: (String) -> Unit = {}) {
        checkRateLimit(response, log)
        check(response.isSuccessful) { "Cloudflare API HTTP ${response.code}" }
    }

    internal fun readResponse(response: Response, log: (String) -> Unit): JSONObject {
        checkStatus(response, log)
        return decode(DpiResponse.read(response, log))
    }

    // Count only content, before OkHttp strips gzip headers and decompresses.
    // Count on each read: responseBodyEnd is not called after a read timeout.
    private fun countBody(response: Response, trace: WarpRegistrationTrace): Response {
        val body = response.body ?: return response
        if (!response.isSuccessful) return response
        val source = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val count = super.read(sink, byteCount)
                if (count > 0) trace.receivedBytes += count
                return count
            }
        }.buffer()
        return response.newBuilder().body(source.asResponseBody(body.contentType(), body.contentLength())).build()
    }

    private fun readRegistrationResponse(response: Response, trace: WarpRegistrationTrace,
                                         limits: WarpRateLimit, calls: RegistrationCalls): JSONObject {
        trace.response(response)
        limits.rejectIfLimited(response.code, response.header("Retry-After"), response.request.method)
        check(response.isSuccessful) { "Cloudflare API HTTP ${response.code}" }
        trace.phase = Phase.READ
        val bytes = try {
            // OkHttp can prefer chunked framing even with a conflicting
            // length. Fail closed on ambiguous framing before parsing credentials.
            val wire = response.networkResponse ?: response
            val lengths = wire.headers("Content-Length")
            val transfers = wire.headers("Transfer-Encoding")
            if (transfers.isNotEmpty() && (lengths.isNotEmpty() ||
                    !transfers.singleOrNull().equals("chunked", ignoreCase = true))) {
                throw IOException("Unexpected response framing")
            }
            val expected = if (lengths.isEmpty()) null else
                DpiResponse.diagnosticLength(lengths.singleOrNull()).toLongOrNull()
                    ?: throw IOException("Invalid response length")
            // Application interceptors may supply a response without going through the network.
            val measured = if (response.networkResponse == null) countBody(response, trace) else response
            DpiResponse.read(measured) {}.also {
                trace.decodedBytes = it.size
                if (expected != null && trace.receivedBytes != expected) {
                    it.fill(0)
                    throw IOException("Incomplete response content")
                }
            }
        } catch (failure: IOException) {
            // A response has already arrived. Do not replay a mutation to repair its body.
            calls.checkCancelled()
            trace.finish(failure)
            throw IllegalStateException("Incomplete WARP API response")
        }
        trace.phase = Phase.JSON
        return decode(bytes, singleObject = true)
    }

    private fun decode(bytes: ByteArray, singleObject: Boolean = false): JSONObject {
        return try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            if (singleObject) {
                check('\u0000' !in text) { "Unexpected end marker in API data" }
                val parser = JSONTokener(text)
                JSONObject(parser).also { check(parser.nextClean() == '\u0000') { "Trailing API data" } }
            } else JSONObject(text)
        } catch (_: CharacterCodingException) {
            throw IllegalStateException("Invalid Cloudflare response encoding")
        } catch (_: JSONException) {
            // JSON parser exceptions can include parts of the response body.
            throw IllegalStateException("Invalid Cloudflare JSON response")
        } finally {
            bytes.fill(0)
        }
    }

    internal fun readResponse(response: Response): JSONObject = readResponse(response) {}
}
