package com.niefigger.hub.subscription.http

import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import java.util.Locale

/** Only fixed labels and numbers; never render arbitrary server or user strings. */
internal object SubscriptionDiagnostics {
    fun request(customAgent: Boolean): String =
        "Subscription request: userAgent=" + if (customAgent) "custom" else "default"

    fun transportSuccess(elapsedMs: Long): String =
        "Subscription transport: success status=200 elapsedMs=${elapsedMs.coerceAtLeast(0L)}"

    fun transportFailure(kind: SubscriptionError, elapsedMs: Long): String =
        "Subscription transport: failure kind=${kind.name} elapsedMs=${elapsedMs.coerceAtLeast(0L)}"

    private fun mediaType(value: String): String = when (value.substringBefore(';').trim().lowercase(Locale.ROOT)) {
        "text/html", "application/xhtml+xml" -> "html"
        "application/json" -> "json"
        "application/yaml", "text/yaml", "application/x-yaml", "text/x-yaml" -> "yaml"
        "text/plain" -> "text"
        "application/octet-stream" -> "binary"
        "" -> "absent"
        else -> "other"
    }

    fun response(response: SubscriptionHttpResponse): String {
        fun present(header: String) = response.header(header).isNotBlank()
        return "Subscription response: chars=${response.body.length}" +
            " media=${mediaType(response.header("Content-Type"))}" +
            " usageHeader=${present("Subscription-Userinfo")}" +
            " titleHeader=${present("profile-title") || present("subscription-name")}" +
            " filenameHeader=${present("content-disposition")}" +
            " intervalHeader=${present("profile-update-interval")}"
    }

    fun structure(response: SubscriptionHttpResponse): String = runCatching {
        val shape = SubscriptionPayloadShape.inspect(response.body)
        fun present(header: String) = response.header(header).isNotBlank()
        "Subscription structure: " + shape.summary() +
            " routingHeader=${present("routing")}" +
            " autoroutingHeader=${present("autorouting")}" +
            " autoconnectHeader=${present("subscription-autoconnect")}" +
            " autoconnectTypeHeader=${present("subscription-autoconnect-type")}"
    }.getOrDefault("Subscription structure: unavailable")

    fun topology(proxies: List<AbstractBean>): String {
        val loopback = proxies.count { it !is com.niefigger.hub.fmt.internal.AutoSelectBean &&
            SubscriptionPayloadShape.isLoopback(it.serverAddress.orEmpty()) }
        val vlessLoopback = proxies.count {
            it is VMessBean && it.alterId == -1 &&
                SubscriptionPayloadShape.isLoopback(it.serverAddress.orEmpty())
        }
        return "Subscription topology: loopbackProfiles=$loopback vlessLoopbackProfiles=$vlessLoopback"
    }

    fun parsed(count: Int, unavailableOnly: Boolean): String =
        "Subscription parsed: profiles=$count unavailableOnly=$unavailableOnly"

    fun rejected(kind: SubscriptionError): String = "Subscription rejected: kind=${kind.name}"
}
