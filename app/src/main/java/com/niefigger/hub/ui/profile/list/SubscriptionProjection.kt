package com.niefigger.hub.ui.profile.list

import com.niefigger.hub.database.*

/** Main lists only. Route pickers, storage operations and runtime use the original group. */
internal class SubscriptionProjection(private val links: Map<Long, Long>, private val owners: List<ProxyEntity>) {
    companion object {
        fun read(): SubscriptionProjection {
            val links = UserAutoSelectStore.linkedSources()
            val owners = links.keys.chunked(500).flatMap { HubDatabase.proxyDao.getEntities(it) }
                .filter { it.type == ProxyEntity.TYPE_USER_AUTO_SELECT }.sortedBy { it.id }
            return SubscriptionProjection(links, owners)
        }
    }

    fun profiles(id: Long, stored: List<ProxyEntity>): List<ProxyEntity> =
        owners.filter { links[it.id] == id } + stored.filterNot { it.id in links }

    fun count(id: Long, stored: Long) = stored - owners.count { it.groupId == id } + owners.count { links[it.id] == id }

    fun visible(groups: List<ProxyGroup>, stored: (Long) -> Long): List<ProxyGroup> = groups.filter { group ->
        !(group.ungrouped || owners.any { it.groupId == group.id }) || count(group.id, stored(group.id)) > 0
    }
}
