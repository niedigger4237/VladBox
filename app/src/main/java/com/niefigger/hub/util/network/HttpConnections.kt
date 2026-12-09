package com.niefigger.hub.util.network

import com.niefigger.hub.util.coroutines.processCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.HttpURLConnection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

suspend fun <T> HttpURLConnection.useCancellable(block: suspend HttpURLConnection.() -> T): T {
    return suspendCancellableCoroutine { cont ->
        // Disconnect independently of the cancelled request: a blocking read
        // may otherwise keep its worker alive until the socket timeout.
        cont.invokeOnCancellation {
            processCoroutineScope.launch(Dispatchers.IO) { runCatching { disconnect() } }
        }
        CoroutineScope(cont.context).launch(Dispatchers.IO) {
            try {
                val result = block()
                if (cont.isActive) cont.resume(result)
            } catch (e: Throwable) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }
}
