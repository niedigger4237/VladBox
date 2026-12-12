package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.fmt.internal.AutoSelectAdmission
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.subscription.http.SubscriptionPayloadShape

/** Prepare parsed profiles before acquiring the persistence fences. */
internal object SubscriptionPreparation {
    suspend fun prepare(
        proxies: List<AbstractBean>,
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        forceResolve: suspend (List<AbstractBean>, Long?) -> Unit,
    ): SubscriptionRefreshPolicy.Prepared {
        require(proxies.isNotEmpty()) { "Subscription contains no valid profiles" }
        proxies.forEach(AutoSelectAdmission::checkProfile)
        proxies.forEach { it.initializeDefaultValues() }
        if (subscription.forceResolve) {
            fun keepAddress(bean: AbstractBean) = bean is AutoSelectBean ||
                SubscriptionPayloadShape.isLoopback(bean.serverAddress.orEmpty())
            val physical = if (proxies.none(::keepAddress)) proxies else proxies.filterNot(::keepAddress)
            if (physical.isNotEmpty()) forceResolve(physical, proxyGroup.id.takeIf { it != 0L })
        }
        return SubscriptionRefreshPolicy.prepare(proxies, subscription.deduplication)
    }
}
