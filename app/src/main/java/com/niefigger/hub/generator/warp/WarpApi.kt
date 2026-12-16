package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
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
import okio.BufferedSink
import org.json.JSONObject
import org.json.JSONException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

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

    /** Reuse one client for the registration, and cancel its active HTTP call
     * when the owning coroutine is cancelled. Never replay an ambiguous POST. */
    internal suspend fun register(connection: Connection, localProxyPort: Int = DEFAULT_LOCAL_PROXY_PORT): WarpAccount =
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { continuation ->
                val calls = RegistrationCalls()
                continuation.invokeOnCancellation { calls.cancel() }
                try {
                    calls.checkCancelled()
                    WarpRateLimit.shared.check()
                    val client = client(connection, localProxyPort)
                    val account = try {
                        if (connection == Connection.Direct) {
                            registerModern(client, calls, allowSplit = true, register = WarpRegistration::registerModern)
                        } else {
                            // Keep existing explicit proxy and native DPI paths unchanged.
                            WarpRegistration.register { method, endpoint, body, token ->
                                WarpRequestPolicy.execute(method, calls::checkCancelled, WarpRateLimit.shared::check) {
                                    calls.execute(client.newCall(buildRequest(method, endpoint, body, token)), ::readResponse)
                                }
                            }
                        }
                    } finally {
                        client.connectionPool.evictAll()
                    }
                    continuation.resume(account)
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        }

    /** Separate device registration for MASQUE, using the modern API only. */
    internal suspend fun registerMasque(connection: Connection, localProxyPort: Int = DEFAULT_LOCAL_PROXY_PORT): MasqueAccount =
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { continuation ->
                val calls = RegistrationCalls()
                continuation.invokeOnCancellation { calls.cancel() }
                try {
                    calls.checkCancelled()
                    WarpRateLimit.shared.check()
                    val client = client(connection, localProxyPort)
                    try {
                        continuation.resume(registerModern(client, calls,
                            allowSplit = connection == Connection.Direct, register = MasqueRegistration::register))
                    } finally { client.connectionPool.evictAll() }
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        }

    private fun <T> registerModern(client: OkHttpClient, calls: RegistrationCalls, allowSplit: Boolean,
                                   register: ((String, String, JSONObject?, String?) -> JSONObject) -> T): T {
        val route = WarpApiHosts.selectRoute(calls::checkCancelled, WarpRateLimit.shared::check,
            { host -> probeModern(client, calls, host) },
            if (allowSplit) ({ host -> withTlsRelay(client) { relayClient -> probeModern(relayClient, calls, host) } }) else null)

        fun registerUsing(selected: OkHttpClient): T =
            register { method, endpoint, body, token ->
                WarpRequestPolicy.execute(method, calls::checkCancelled, WarpRateLimit.shared::check) {
                    calls.execute(selected.newCall(buildModernRequest(route.host, method, endpoint, body, token)), ::readResponse)
                }
            }
        // The selected host and transport are pinned before POST. No fallthrough after it.
        return if (route.split) withTlsRelay(client, ::registerUsing) else registerUsing(client)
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

    private fun probeModern(client: OkHttpClient, calls: RegistrationCalls, host: String) {
        val negotiating = AtomicBoolean(false)
        val probeClient = client.newBuilder()
            .connectionPool(ConnectionPool())
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun secureConnectStart(call: Call) { negotiating.set(true) }
                override fun secureConnectEnd(call: Call, handshake: Handshake?) { negotiating.set(false) }
            })
            .build()
        try {
            calls.execute(probeClient.newCall(buildModernRequest(host, "GET", "reg", null, null))) { response ->
                checkRateLimit(response)
                check(DpiProbe.acceptableStatus(response.code)) {
                    "Cloudflare API preflight HTTP ${response.code}"
                }
                try {
                    DpiResponse.drain(response) {}
                } catch (_: IOException) {
                    // An HTTP response was received. Do not switch registration
                    // providers on a malformed or incomplete HTTP response.
                    throw IllegalStateException("Incomplete Cloudflare API preflight response")
                }
            }
        } catch (e: IOException) {
            calls.checkCancelled()
            // Do not classify certificate failures or generic SSL failures as network filtering.
            if (negotiating.get() && (e is SocketTimeoutException || e is SocketException || e is EOFException))
                throw WarpApiHosts.TlsProbeFailure(e)
            throw e
        } finally {
            probeClient.connectionPool.evictAll()
        }
    }

    private fun client(connection: Connection, localProxyPort: Int = DEFAULT_LOCAL_PROXY_PORT): OkHttpClient {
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
        // Reuse TLS setup, but isolate the pool to one operation. POST and PATCH
        // may reuse their connection; no idle socket remains owned afterward.
        return base.newBuilder().proxy(proxy).connectionPool(ConnectionPool()).build()
    }

    internal fun buildRequest(method: String, endpoint: String, body: JSONObject?, token: String?): Request {
        require(method in setOf("POST", "PATCH", "GET"))
        require(endpoint.matches(Regex("reg(/[A-Za-z0-9_-]+)?")))
        val payload = if (method == "GET") null else
            (body?.toString() ?: "{}").toRequestBody("application/json".toMediaType())
        // OkHttp must not replay POST even on HTTP follow-up responses.
        val requestBody = if (method == "POST") object : RequestBody() {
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
        val bytes = DpiResponse.read(response, log)
        return try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            JSONObject(text)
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
