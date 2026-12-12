package com.niefigger.hub.database

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.ChainBean

internal class AutoSelectTopologyConflict : IllegalArgumentException(
    "Auto Select cannot be used in Proxy Chain or with front/landing proxies"
)

/** Detect Auto Select dependencies without expanding repeated physical hops. */
internal object AutoSelectTopologyPolicy {
    fun containsAutoSelect(ids: List<Long>, lookup: (Long) -> ProxyEntity?): Boolean {
        val pending = java.util.ArrayDeque<Long>()
        val seen = hashSetOf<Long>()
        fun enqueue(id: Long) {
            if (id > 0 && seen.add(id)) pending.addLast(id)
        }
        ids.forEach(::enqueue)
        while (pending.isNotEmpty()) {
            val entity = lookup(pending.removeFirst()) ?: continue
            if (entity.isAutoGroup()) return true
            entity.chainBean?.proxies?.forEach(::enqueue)
        }
        return false
    }

    fun requireChain(bean: AbstractBean, lookup: (Long) -> ProxyEntity?) {
        if (bean is ChainBean && containsAutoSelect(bean.proxies, lookup)) throw AutoSelectTopologyConflict()
    }

    fun requireGroup(group: ProxyGroup, members: List<AbstractBean>, lookup: (Long) -> ProxyEntity?) {
        val hops = listOf(group.frontProxy, group.landingProxy).filter { it > 0 }
        if (hops.isNotEmpty() && (members.any { it is AutoSelectBean || it is com.niefigger.hub.fmt.internal.UserAutoSelectRef } ||
                containsAutoSelect(hops, lookup))) throw AutoSelectTopologyConflict()
    }
}
