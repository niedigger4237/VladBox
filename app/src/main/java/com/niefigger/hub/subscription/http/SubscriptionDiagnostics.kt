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

    /** These profiles are already validated and staged; diagnostics never admit them. */
    fun autoSelect(proxies: List<AbstractBean>): String = runCatching {
        val groups = proxies.filterIsInstance<com.niefigger.hub.fmt.internal.AutoSelectBean>()
        var members = 0
        val strategies = linkedMapOf("leastPing" to 0, "leastLoad" to 0, "random" to 0, "roundRobin" to 0)
        val monitors = linkedMapOf("NONE" to 0, "OBSERVATORY" to 0, "BURST" to 0)
        for (bean in groups) {
            val d = org.json.JSONObject(bean.definition)
            members += d.getJSONArray("members").length()
            val strategy = d.getJSONObject("strategy").getString("type")
            val monitor = d.getString("monitorKind")
            strategies[strategy]?.let { strategies[strategy] = it + 1 }
            monitors[monitor]?.let { monitors[monitor] = it + 1 }
        }
        "Subscription Auto Select: stagedGroups=${groups.size} members=$members" +
            strategies.entries.joinToString("", transform = { " ${it.key}=${it.value}" }) +
            monitors.entries.joinToString("", transform = { " ${it.key}=${it.value}" })
    }.getOrDefault("Subscription Auto Select: unavailable")

    fun format(expectation: SubscriptionFormatNegotiation.Expectation, accepted: Boolean): String =
        "Subscription format: expected=${expectation.name} matched=$accepted"

    fun parsed(count: Int, unavailableOnly: Boolean): String =
        "Subscription parsed: profiles=$count unavailableOnly=$unavailableOnly"

    fun rejected(kind: SubscriptionError): String = "Subscription rejected: kind=${kind.name}"
}
