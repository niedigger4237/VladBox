package com.niefigger.hub.generator.warp

import okhttp3.Call

/** Read-only API preflight; successful GETs do not guarantee registration. */
internal object DpiProbe {
    const val ATTEMPTS = 2

    fun acceptableStatus(code: Int): Boolean = code in 200..299 || code == 404 || code == 405

    /** Only preflight GETs use a disposable exchange. Response.close() alone
     * can try to drain an HTTP/1 body to reuse its socket. Abort this GET
     * before RegistrationCalls closes the response, even on a rejected status.
     * The owner's cancellation flag remains independent of this Call. */
    fun status(calls: RegistrationCalls, call: Call, limits: WarpRateLimit,
               onStatus: (Int) -> Unit = {}): Int {
        val request = call.request()
        require(request.method == "GET" && request.isHttps)
        return calls.execute(call) { response ->
            try {
                onStatus(response.code)
                limits.rejectIfLimited(response.code, response.header("Retry-After"), "GET")
                response.code
            } finally {
                call.cancel()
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
