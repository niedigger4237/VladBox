package com.niefigger.hub.generator.warp

import okhttp3.Protocol
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** One sequential registration. Only closed categories and numeric metadata
 * cross the IO/UI boundary. No Call, throwable, URL, body, ID or token is retained. */
internal class WarpRegistrationTrace : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<WarpRegistrationTrace>
    enum class Step { INIT, GET, POST, PATCH }
    enum class Phase {
        START, COOLDOWN, DNS, CONNECT, TLS, SEND, HEADERS, HTTP, READ, JSON,
        KEY_GENERATION, RESULT, CREDENTIALS, CONFIG, ADDRESSES, PEER, ENDPOINT, PUBLIC_KEY
    }
    enum class Route { DIRECT, LOCAL_PROXY, CUSTOM_PROXY, DIRECT_RELAY, BYEDPI }
    enum class Code {
        DNS, CONNECT, TLS, TIMEOUT, NETWORK, HTTP, RATE_LIMIT, INCOMPLETE_RESPONSE,
        INVALID_JSON, API_REJECTED, INVALID_CREDENTIALS, INVALID_CONFIG, INVALID_ADDRESSES,
        INVALID_PEER, INVALID_ENDPOINT, INVALID_PUBLIC_KEY, KEY_GENERATION, CANCELLED, INTERNAL
    }

    /** Content bytes after transfer framing, before transparent gzip decoding. */
    data class Body(
        val expected: Long?, val received: Long, val encoding: String, val chunked: Boolean,
        val decoded: Int?
    )

    data class Event(
        val step: Step, val phase: Phase, val route: Route, val host: String?,
        val status: Int?, val code: Code?, val elapsedMs: Long, val retryAt: Long?,
        val apiHttp: Protocol?, val body: Body?
    ) {
        fun fields() = buildString {
            append("stage=").append(step).append(" phase=").append(phase)
            append(" via=").append(route)
            host?.takeIf { it in WarpApiHosts.ordered }?.let { append(" api=").append(it) }
            status?.let { append(" status=").append(it) }
            code?.let { append(" code=").append(it) }
            retryAt?.let { append(" retry_at_ms=").append(it) }
            append(" elapsed_ms=").append(elapsedMs)
            apiHttp?.let { append(" api_http=").append(it) }
            body?.let {
                append(" expected_bytes=").append(it.expected?.toString() ?: "unknown")
                append(" received_bytes=").append(it.received)
                append(" encoding=").append(it.encoding)
                if (it.chunked) append(" chunked=true")
                if (it.decoded != null && it.encoding != "identity") append(" decoded_bytes=").append(it.decoded)
            }
        }
    }

    private val records = ArrayList<Event>(8)
    val events: List<Event> get() = records
    private var step = Step.INIT
    private var route = Route.DIRECT
    private var host: String? = null
    private var status: Int? = null
    var apiHttp: Protocol? = null
    private var body: Body? = null
    var receivedBytes = 0L
    var decodedBytes: Int? = null
    private var started = System.nanoTime()
    var phase = Phase.START
    private var open = true

    fun prepare(connection: WarpApi.Connection) {
        prepare(when (connection) {
            WarpApi.Connection.Direct -> Route.DIRECT
            WarpApi.Connection.LocalProxy -> Route.LOCAL_PROXY
            is WarpApi.Connection.CustomProxy -> Route.CUSTOM_PROXY
        })
    }

    fun prepare(via: Route) {
        step = Step.INIT
        route = via
        host = null
        resetResponse()
        started = System.nanoTime()
        open = true
        phase = Phase.COOLDOWN
    }

    fun begin(method: Step, api: String, split: Boolean) {
        require(api in WarpApiHosts.ordered)
        step = method
        host = api
        if (split) route = Route.DIRECT_RELAY
        resetResponse()
        phase = Phase.START
        started = System.nanoTime()
        open = true
    }

    private fun resetResponse() {
        status = null
        apiHttp = null
        body = null
        receivedBytes = 0
        decodedBytes = null
    }

    fun response(response: Response) {
        status = response.code.takeIf { it in 100..599 }
        apiHttp = response.protocol
        phase = Phase.HTTP
        if (step == Step.GET || !response.isSuccessful) return
        val wire = response.networkResponse ?: response
        val chunked = wire.header("Transfer-Encoding").equals("chunked", true)
        val length = DpiResponse.diagnosticLength(wire.header("Content-Length")).toLongOrNull()
            ?: response.body?.contentLength()?.takeIf { it >= 0 }
        body = Body(if (chunked) null else length, 0,
            DpiResponse.diagnosticEncoding(wire.header("Content-Encoding"), "identity"), chunked, null)
    }

    fun finish(error: Exception? = null) {
        if (!open) return
        open = false
        if (records.size >= 8) records.removeAt(0)
        records += Event(step, phase, route, host, status, error?.let(::category),
            (System.nanoTime() - started).coerceAtLeast(0) / 1_000_000,
            (error as? WarpRateLimited)?.retryAtMillis, apiHttp,
            body?.copy(received = receivedBytes, decoded = decodedBytes))
    }

    private fun category(error: Exception): Code {
        if (error is CancellationException) return Code.CANCELLED
        if (error is WarpRateLimited) return Code.RATE_LIMIT
        if (phase == Phase.HTTP) return Code.HTTP
        if (phase == Phase.JSON) return Code.INVALID_JSON
        val causes = generateSequence<Throwable>(error) { it.cause }.take(6)
        if (causes.any { it is SSLException || it is CertificateException }) return Code.TLS
        if (causes.any { it is InterruptedIOException }) return Code.TIMEOUT
        if (causes.any { it is UnknownHostException }) return Code.DNS
        if (phase == Phase.READ || (phase == Phase.HEADERS && causes.any { it is EOFException || it is ProtocolException }))
            return Code.INCOMPLETE_RESPONSE
        if (error is ConnectException) return Code.CONNECT
        return when (phase) {
            Phase.KEY_GENERATION -> Code.KEY_GENERATION
            Phase.RESULT -> Code.API_REJECTED
            Phase.CREDENTIALS -> Code.INVALID_CREDENTIALS
            Phase.CONFIG -> Code.INVALID_CONFIG
            Phase.ADDRESSES -> Code.INVALID_ADDRESSES
            Phase.PEER -> Code.INVALID_PEER
            Phase.ENDPOINT -> Code.INVALID_ENDPOINT
            Phase.PUBLIC_KEY -> Code.INVALID_PUBLIC_KEY
            Phase.TLS -> Code.TLS
            else -> if (error is IOException) Code.NETWORK else Code.INTERNAL
        }
    }
}
