package com.niefigger.hub.generator.warp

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

    data class Event(
        val step: Step, val phase: Phase, val route: Route, val host: String?,
        val status: Int?, val code: Code?, val elapsedMs: Long, val retryAt: Long?
    ) {
        fun fields() = buildString {
            append("stage=").append(step).append(" phase=").append(phase)
            append(" via=").append(route)
            host?.takeIf { it in WarpApiHosts.ordered }?.let { append(" api=").append(it) }
            status?.let { append(" status=").append(it) }
            code?.let { append(" code=").append(it) }
            retryAt?.let { append(" retry_at_ms=").append(it) }
            append(" elapsed_ms=").append(elapsedMs)
        }
    }

    private val records = ArrayList<Event>(8)
    val events: List<Event> get() = records
    private var step = Step.INIT
    private var route = Route.DIRECT
    private var host: String? = null
    private var status: Int? = null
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
        status = null
        started = System.nanoTime()
        open = true
        phase = Phase.COOLDOWN
    }

    fun begin(method: Step, api: String, split: Boolean) {
        require(api in WarpApiHosts.ordered)
        step = method
        host = api
        if (split) route = Route.DIRECT_RELAY
        status = null
        phase = Phase.START
        started = System.nanoTime()
        open = true
    }

    fun response(code: Int) {
        status = code.takeIf { it in 100..599 }
        phase = Phase.HTTP
    }

    fun finish(error: Exception? = null) {
        if (!open) return
        open = false
        if (records.size >= 8) records.removeAt(0)
        records += Event(step, phase, route, host, status, error?.let(::category),
            (System.nanoTime() - started).coerceAtLeast(0) / 1_000_000,
            (error as? WarpRateLimited)?.retryAtMillis)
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
