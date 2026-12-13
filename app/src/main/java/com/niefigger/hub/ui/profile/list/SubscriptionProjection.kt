package com.niefigger.hub.ui.profile.list

import com.niefigger.hub.database.*

/** Main lists only. Route pickers, storage operations and runtime use the original group. */
internal class SubscriptionProjection(private val links: Map<Long, Long>, private val owners: List<ProxyEntity>) {
    companion object {
        fun read(): SubscriptionProjection = HubDatabase.instance.runInTransaction(java.util.concurrent.Callable {
            val attached = HubDatabase.instance.userAutoSelectDao().all()
                .filter { it.logicalId != null && it.sourceId != null }.associateBy { requireNotNull(it.logicalId) }
            val owners = attached.keys.chunked(500).flatMap { HubDatabase.proxyDao.getEntities(it) }
                .filter { it.type == ProxyEntity.TYPE_USER_AUTO_SELECT && it.uuid == attached[it.id]?.uuid }
                .sortedBy { it.id }
            val links = owners.associate { it.id to requireNotNull(attached.getValue(it.id).sourceId) }
            for (id in attached.keys - links.keys) com.niefigger.hub.util.logging.Logs.w(
                "UI_PROJECTION_MISSING sourceId=${attached.getValue(id).sourceId} logicalId=$id")
            SubscriptionProjection(links, owners)
        })

        fun rows(source: Long): List<ProxyEntity> = HubDatabase.instance.runInTransaction(java.util.concurrent.Callable {
            read().profiles(source, HubDatabase.proxyDao.getByGroup(source))
        })
    }

    fun profiles(id: Long, stored: List<ProxyEntity>): List<ProxyEntity> =
        owners.filter { links[it.id] == id } + stored.filterNot { it.id in links }

    fun count(id: Long, stored: Long) = stored - owners.count { it.groupId == id } + owners.count { links[it.id] == id }

    fun visible(groups: List<ProxyGroup>, stored: (Long) -> Long): List<ProxyGroup> = groups.filter { group ->
        !(group.ungrouped || owners.any { it.groupId == group.id }) || count(group.id, stored(group.id)) > 0
    }
}
