package com.niefigger.hub.generator.warp

import java.io.IOException
import javax.net.ssl.SSLException

/** Choose a modern API host using only read-only requests. Never replay POST. */
internal object WarpApiHosts {
    val ordered = listOf("api.devices.cloudflare.com", "api.cloudflareclient.com")

    data class Route(val host: String, val split: Boolean)

    /** Only thrown by exhausted read-only route selection, never by registration. */
    class PreflightUnavailable(cause: IOException?) : IOException("No WARP API host is reachable", cause)

    /** An IO failure during TLS negotiation, not an HTTP or certificate error. */
    class TlsProbeFailure(cause: IOException) : IOException("WARP TLS preflight failed", cause)

    fun select(checkCancelled: () -> Unit, checkRateLimit: () -> Unit,
               probe: (String) -> Unit): String =
        selectRoute(checkCancelled, checkRateLimit, probe, null).host

    fun selectRoute(checkCancelled: () -> Unit, checkRateLimit: () -> Unit,
                    probe: (String) -> Unit, splitProbe: ((String) -> Unit)?): Route {
        val tlsFailed = mutableListOf<String>()
        var lastFailure: IOException? = null

        fun attempt(host: String, split: Boolean, action: (String) -> Unit): Route? {
            checkCancelled()
            checkRateLimit()
            try {
                action(host)
                checkCancelled()
                checkRateLimit()
                return Route(host, split)
            } catch (e: IOException) {
                checkCancelled()
                checkRateLimit()
                if (e is SSLException || e is PreflightUnavailable) throw e
                if (!split && e is TlsProbeFailure) tlsFailed.add(host)
                lastFailure = e
                return null
            }
        }
        for (host in ordered) attempt(host, false, probe)?.let { return it }
        if (splitProbe != null) {
            for (host in tlsFailed) attempt(host, true, splitProbe)?.let { return it }
        }
        throw PreflightUnavailable(lastFailure)
    }

}
