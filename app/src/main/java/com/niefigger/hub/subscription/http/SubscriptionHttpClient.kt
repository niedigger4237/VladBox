package com.niefigger.hub.subscription.http

import android.annotation.SuppressLint
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.Util
import com.niefigger.hub.util.network.USER_AGENT
import libcore.Libcore
import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.subscription.error.subscriptionFailure
import kotlinx.coroutines.CancellationException

/** Keep response credentials out of generated toString implementations. */
internal class SubscriptionHttpResponse(
    val body: String,
    private val readHeader: (String) -> String,
) {
    fun header(name: String): String = readHeader(name)
}

/** Transport only: no profile parsing or group/database mutation. */
internal object SubscriptionHttpClient {
    fun effectiveUserAgent(custom: String): String =
        custom.takeIf { it.isNotBlank() } ?: USER_AGENT

    @SuppressLint("Recycle")
    fun fetch(link: String, customUserAgent: String): SubscriptionHttpResponse = try {
        val response = Libcore.newHttpClient().apply {
            trySocks5(DataStore.mixedPort)
            tryH3Direct()
            when (DataStore.appTLSVersion) {
                "1.3" -> restrictedTLS()
            }
        }.newRequest().apply {
            if (DataStore.allowInsecureOnRequest) {
                allowInsecure()
            }
            setURL(link)
            setUserAgent(effectiveUserAgent(customUserAgent))
        }.execute()
        SubscriptionHttpResponse(Util.getStringBox(response.contentString)) { header ->
            Util.getStringBox(response.getHeader(header))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Libcore exposes non-200 status as an exception, not a status field.
        // Never propagate the original message: it may include response data.
        throw subscriptionFailure(SubscriptionError.fromTransportMessage(e.message))
    }
}
