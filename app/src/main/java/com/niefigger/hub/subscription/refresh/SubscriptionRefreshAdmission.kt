package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean

/** Validate the freshly read subscription inside the caller's existing transaction. */
internal object SubscriptionRefreshAdmission {
    fun requireCurrent(
        freshGroup: ProxyGroup?,
        subscription: SubscriptionBean,
        link: String,
        byUser: Boolean,
        isConnected: () -> Boolean,
    ): Pair<ProxyGroup, SubscriptionBean> {
        val current = freshGroup
            ?: error("Subscription group no longer exists")
        require(current.type == com.niefigger.hub.GroupType.SUBSCRIPTION) {
            "Group is no longer a subscription"
        }
        val settings = current.subscription ?: error("Group is no longer a subscription")
        require(settings.link == link && settings.forceResolve == subscription.forceResolve &&
            settings.deduplication == subscription.deduplication &&
            settings.customUserAgent == subscription.customUserAgent &&
            settings.requestHeaders == subscription.requestHeaders &&
            (settings.responseFormat ?: SubscriptionBean.FORMAT_AUTO) ==
                (subscription.responseFormat ?: SubscriptionBean.FORMAT_AUTO) &&
            settings.sendDeviceId == subscription.sendDeviceId &&
            settings.legacyDeviceId == subscription.legacyDeviceId &&
            settings.sendDeviceInfo == subscription.sendDeviceInfo &&
            settings.updateWhenConnectedOnly == subscription.updateWhenConnectedOnly &&
            (byUser || (settings.autoUpdate == true &&
                (!settings.updateWhenConnectedOnly || isConnected())))) {
            "Subscription settings changed during update; refresh again"
        }
        return current to settings
    }
}
