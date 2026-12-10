package com.niefigger.hub.generator.warp

import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Only the idempotent account activation PATCH may be retried.
 * Transport failures after POST never replay account creation. */
internal object WarpRequestPolicy {
    fun <T> execute(method: String, checkCancelled: () -> Unit,
                    checkRateLimit: () -> Unit, onRetry: (IOException) -> Unit = {},
                    request: () -> T): T {
        val attempts = if (method == "PATCH") 2 else 1
        for (attempt in 1..attempts) {
            checkCancelled()
            checkRateLimit()
            try {
                val result = request()
                checkCancelled()
                return result
            } catch (e: IOException) {
                checkCancelled()
                if (attempt == attempts || e is SSLPeerUnverifiedException ||
                    e is SSLHandshakeException) throw e
                // Cancellation and rate limiting are checked again before retry.
                onRetry(e)
            }
        }
        error("Unreachable request policy")
    }
}
