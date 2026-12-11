package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.AbstractBean

/** Prepare parsed profiles before acquiring the persistence fences. */
internal object SubscriptionPreparation {
    suspend fun prepare(
        proxies: List<AbstractBean>,
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        forceResolve: suspend (List<AbstractBean>, Long?) -> Unit,
    ): SubscriptionRefreshPolicy.Prepared {
        require(proxies.isNotEmpty()) { "Subscription contains no valid profiles" }
        require(proxies.none { it is com.niefigger.hub.fmt.internal.AutoSelectBean }) {
            com.niefigger.hub.database.ProxyEntity.AUTO_SELECT_NOT_READY
        }
        proxies.forEach { it.initializeDefaultValues() }
        if (subscription.forceResolve) forceResolve(proxies, proxyGroup.id.takeIf { it != 0L })
        return SubscriptionRefreshPolicy.prepare(proxies, subscription.deduplication)
    }
}
