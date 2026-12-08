package com.niefigger.hub.group

import android.annotation.SuppressLint
import androidx.core.net.toUri
import com.niefigger.hub.R
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.ktx.*
import com.niefigger.hub.utils.Util
import libcore.Libcore

/** Acquire and parse subscription content before refresh preparation or persistence. */
internal object SubscriptionAcquisition {
    @SuppressLint("Recycle")
    suspend fun load(
        proxyGroup: ProxyGroup, subscription: SubscriptionBean, link: String,
    ): List<AbstractBean> {
        var proxies: List<AbstractBean>
        if (link.startsWith("content://")) {
            val contentText = app.contentResolver.openInputStream(link.toUri())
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
                setURL(subscription.link)
                setUserAgent(subscription.customUserAgent.takeIf { it.isNotBlank() } ?: USER_AGENT)
            }.execute()
            proxies = SubscriptionFormatParser.parseRaw(Util.getStringBox(response.contentString))
                ?: error(app.getString(R.string.no_proxies_found))

            subscription.subscriptionUserinfo =
                Util.getStringBox(response.getHeader("Subscription-Userinfo"))

            // 修改默认名字
            if (proxyGroup.name?.startsWith("Subscription #") == true) {
                var remoteName = Util.getStringBox(response.getHeader("content-disposition"))
                if (remoteName.isNotBlank()) {
                    remoteName = Util.decodeFilename(remoteName)
                    if (remoteName.isNotBlank()) {
                        proxyGroup.name = remoteName
                    }
                }
            }
        }
        return proxies
    }
}
