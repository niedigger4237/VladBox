package com.niefigger.hub.database

import com.niefigger.hub.config.wireguard.proton.HandshakeIssue
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import com.niefigger.hub.GroupType
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.config.ProtonWarpProfile
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.ChainBean

internal class AutoSelectTopologyConflict : IllegalArgumentException(
    "Auto Select cannot be used in Proxy Chain or with front/landing proxies"
)

/** Detect Auto Select dependencies without expanding repeated physical hops. */
internal object AutoSelectTopologyPolicy {
    fun handshake(bean: AbstractBean) = bean is ConfigBean && ProtonWarpProfile.isHandshake(bean)

    fun requireStandalone(group: ProxyGroup?) {
        if (group == null || group.type != GroupType.BASIC || group.isSelector ||
            group.frontProxy > 0 || group.landingProxy > 0) throw HandshakeIssue(Code.HD_GROUP)
    }

    fun containsAutoSelect(ids: List<Long>, lookup: (Long) -> ProxyEntity?): Boolean =
        contains(ids, lookup) { it.isAutoGroup() }

    fun containsHandshake(ids: List<Long>, lookup: (Long) -> ProxyEntity?): Boolean =
        contains(ids, lookup) { it.configBean?.let(ProtonWarpProfile::isHandshake) == true }

    private fun contains(ids: List<Long>, lookup: (Long) -> ProxyEntity?, matches: (ProxyEntity) -> Boolean): Boolean {
        val pending = java.util.ArrayDeque<Long>()
        val seen = hashSetOf<Long>()
        fun enqueue(id: Long) {
            if (id > 0 && seen.add(id)) pending.addLast(id)
        }
        ids.forEach(::enqueue)
        while (pending.isNotEmpty()) {
            val entity = lookup(pending.removeFirst()) ?: continue
            if (matches(entity)) return true
            entity.chainBean?.proxies?.forEach(::enqueue)
        }
        return false
    }

    fun requireChain(bean: AbstractBean, lookup: (Long) -> ProxyEntity?) {
        if (bean is ChainBean && containsHandshake(bean.proxies, lookup)) throw HandshakeIssue(Code.HD_GROUP)
        if (bean is ChainBean && containsAutoSelect(bean.proxies, lookup)) throw AutoSelectTopologyConflict()
    }

    fun requireGroup(group: ProxyGroup, members: List<AbstractBean>, lookup: (Long) -> ProxyEntity?) {
        val hops = listOf(group.frontProxy, group.landingProxy).filter { it > 0 }
        if (members.any(::handshake)) requireStandalone(group)
        if (hops.isNotEmpty() && containsHandshake(hops, lookup)) throw HandshakeIssue(Code.HD_GROUP)
        if (hops.isNotEmpty() && (members.any { it is AutoSelectBean || it is com.niefigger.hub.fmt.internal.UserAutoSelectRef } ||
                containsAutoSelect(hops, lookup))) throw AutoSelectTopologyConflict()
    }
}
