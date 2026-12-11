package com.niefigger.hub.subscription.http

import com.niefigger.hub.subscription.http.SubscriptionResponseMetadata
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.subscription.parse.HappSubscriptionLink
import com.niefigger.hub.subscription.parse.SubscriptionResponsePolicy
import com.niefigger.hub.util.logging.Logs
import android.annotation.SuppressLint
import androidx.core.net.toUri
import com.niefigger.hub.R
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.network.USER_AGENT
import com.niefigger.hub.util.Util
import libcore.Libcore

/** Acquire and parse subscription content before refresh preparation or persistence. */
internal object SubscriptionAcquisition {
    @SuppressLint("Recycle")
    suspend fun load(
        proxyGroup: ProxyGroup, subscription: SubscriptionBean, link: String,
    ): List<AbstractBean> {
        var proxies: List<AbstractBean>
        val resolvedLink = if (HappSubscriptionLink.recognizes(link)) HappSubscriptionLink.resolve(link) else link
        if (resolvedLink.startsWith("content://")) {
            val contentText = app.contentResolver.openInputStream(resolvedLink.toUri())
                ?.bufferedReader()?.use { it.readText() }

            proxies = contentText?.let { SubscriptionFormatParser.parseRaw(contentText) }
                ?: error(app.getString(R.string.no_proxies_found_in_subscription))
        } else {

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
                setURL(resolvedLink)
                setUserAgent(subscription.customUserAgent.takeIf { it.isNotBlank() } ?: USER_AGENT)
            }.execute()
            proxies = SubscriptionFormatParser.parseRaw(Util.getStringBox(response.contentString))
                ?: error(app.getString(R.string.no_proxies_found))

            if (SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(proxies)) {
                Logs.w("Subscription response rejected: only unavailable VLESS sentinels")
                error(app.getString(R.string.subscription_unavailable_response))
            }

            SubscriptionResponseMetadata.apply(proxyGroup, subscription) { header ->
                Util.getStringBox(response.getHeader(header))
            }
        }
        return proxies
    }
}
