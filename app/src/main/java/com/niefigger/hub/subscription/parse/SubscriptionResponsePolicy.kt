package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.v2ray.VMessBean

/** A response consisting entirely of the observed non-routable VLESS sentinel
 * is not a usable subscription update. Never match on localized profile names. */
internal object SubscriptionResponsePolicy {
    fun containsOnlyUnavailableSentinels(proxies: List<AbstractBean>): Boolean =
        proxies.isNotEmpty() && proxies.all {
            it is VMessBean && it.alterId == -1 && it.serverAddress == "0.0.0.0" && it.serverPort == 1
        }
}
