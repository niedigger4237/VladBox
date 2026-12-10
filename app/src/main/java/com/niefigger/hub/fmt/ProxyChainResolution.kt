package com.niefigger.hub.fmt

import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.internal.ChainBean

/** Resolve one build's physical chain and record the actual profile/group dependencies. */
internal fun ProxyEntity.resolveBuildChain(
    dependencyIds: MutableSet<Long>, dependencyGroups: MutableSet<Long>,
): MutableList<ProxyEntity> {
    fun ProxyEntity.resolvePhysicalChain(): List<ProxyEntity> =
        ProxyChainOrder.flatten(this, { it.id }, {
            dependencyIds.add(it.id)
            (it.requireBean() as? ChainBean)?.proxies
        }, { ids -> HubDatabase.proxyDao.getEntities(ids).associateBy { it.id } })

    dependencyGroups.add(groupId)
    val thisGroup = HubDatabase.groupDao.getById(groupId)
    fun resolveGroupHop(id: Long?, label: String): List<ProxyEntity> {
        if (id == null || id <= 0) return emptyList()
        // A configured group proxy can itself be selected as the active profile.
        if (id == this.id) return emptyList()
        val hop = HubDatabase.proxyDao.getById(id) ?: error("Missing $label proxy: $id")
        return hop.resolvePhysicalChain()
    }
    return ProxyChainOrder.dialOrder(
        resolveGroupHop(thisGroup?.frontProxy, "front"),
        resolvePhysicalChain(),
        resolveGroupHop(thisGroup?.landingProxy, "landing")
    ).toMutableList()
}
