package com.niefigger.hub.subscription.http

import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.subscription.resolve.SubscriptionResolver
import com.niefigger.hub.subscription.parse.SubscriptionResponsePolicy
import com.niefigger.hub.util.logging.Logs
import androidx.core.net.toUri
import com.niefigger.hub.R
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.util.android.app

/** Acquire and parse subscription content before refresh preparation or persistence. */
internal object SubscriptionAcquisition {
    suspend fun load(
        proxyGroup: ProxyGroup, subscription: SubscriptionBean, link: String,
    ): List<AbstractBean> {
        var proxies: List<AbstractBean>
        val resolvedLink = SubscriptionResolver.resolve(link)
        if (resolvedLink.startsWith("content://")) {
            val contentText = app.contentResolver.openInputStream(resolvedLink.toUri())
                ?.bufferedReader()?.use { it.readText() }

            proxies = contentText?.let { SubscriptionFormatParser.parseRaw(contentText) }
                ?: error(app.getString(R.string.no_proxies_found_in_subscription))
        } else {

            val response = SubscriptionHttpClient.fetch(resolvedLink, subscription.customUserAgent)
            proxies = SubscriptionFormatParser.parseRaw(response.body)
                ?: error(app.getString(R.string.no_proxies_found))

            if (SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(proxies)) {
                Logs.w("Subscription response rejected: only unavailable VLESS sentinels")
                error(app.getString(R.string.subscription_unavailable_response))
            }

            SubscriptionResponseMetadata.apply(proxyGroup, subscription, response::header)
        }
        return proxies
    }
}
