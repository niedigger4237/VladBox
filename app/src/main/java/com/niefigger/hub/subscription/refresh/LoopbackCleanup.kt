package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.AbstractBean

/** Protected endpoints keep their exact row, including overrides, counters and UUID.
 * Never let name-based rotation match a retained loopback to a public server. */
internal class LoopbackCleanup(
    val plan: SubscriptionRefreshPolicy.Plan, val retained: List<ProxyEntity>, val removed: Int,
) {
    companion object {
        fun prepare(old: List<ProxyEntity>, incoming: List<AbstractBean>, clean: Boolean,
                    protected: (ProxyEntity) -> Boolean): LoopbackCleanup {
            if (!clean) return LoopbackCleanup(SubscriptionRefreshPolicy.match(old, incoming), emptyList(), 0)
            val (local, physical) = old.partition { SubscriptionSelection.localTransport(it.requireBean()) }
            val (keep, remove) = local.partition { !SubscriptionSelection.local(it.requireBean()) || protected(it) }
            val matched = SubscriptionRefreshPolicy.match(physical, incoming.filterNot(SubscriptionSelection::local))
            return LoopbackCleanup(matched.copy(removed = matched.removed + remove), keep, remove.size)
        }
    }
}
