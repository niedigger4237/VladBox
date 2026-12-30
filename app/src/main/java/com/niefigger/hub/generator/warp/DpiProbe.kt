package com.niefigger.hub.generator.warp

import java.io.IOException
import java.net.Socket
import okhttp3.Request
import okhttp3.Response
import okhttp3.OkHttpClient
import okhttp3.Protocol

/** Read-only API preflight; successful GETs do not guarantee registration. */
internal object DpiProbe {
    const val ATTEMPTS = 2

    fun acceptableStatus(code: Int): Boolean = code in 200..299 || code == 404 || code == 405

    /** Only the authenticated status and rate-limit headers matter on this
     * disposable GET. RegistrationCalls closes the response in use(). */
    fun status(calls: RegistrationCalls, builder: OkHttpClient.Builder, request: Request,
               limits: WarpRateLimit, onStatus: (Response) -> Unit = {}): Int {
        require(request.method == "GET" && request.isHttps)
        var http1Socket: Socket? = null
        val client = builder.addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            http1Socket = when (response.protocol) {
                Protocol.HTTP_1_0, Protocol.HTTP_1_1 -> chain.connection()?.socket()
                else -> null // Never change the timeout on a multiplexed connection.
            }
            response
        }.build()
        val call = client.newCall(request)
        return calls.execute(call) { response ->
            try {
                onStatus(response)
                limits.rejectIfLimited(response.code, response.header("Retry-After"), "GET")
                response.code
            } finally {
                // OkHttp may spend 100 ms discarding an HTTP/1 body on close.
                // Give only this source zero drain time. Let OkHttp close TLS
                // normally, or reset the HTTP/2 stream. Call.cancel() is for
                // user cancellation: aborting the raw socket on every success
                // can strand native Conscrypt pipe descriptors until GC.
                response.body?.source()?.timeout()?.deadlineNanoTime(System.nanoTime())
                // Even after the Okio deadline expires, TLS close can wait
                // for peer input. Bound this final read only after processing
                // the status (including 429). Zero SO_TIMEOUT means infinite.
                try {
                    http1Socket?.soTimeout = 1
                } catch (_: IOException) {
                    call.cancel()
                }
            }
        }
    }

    fun repeat(checkCancelled: () -> Unit, probe: (Int) -> Boolean): Boolean {
        for (attempt in 1..ATTEMPTS) {
            checkCancelled()
            val accepted = probe(attempt)
            checkCancelled()
            if (!accepted) return false
        }
        return true
    }
}
