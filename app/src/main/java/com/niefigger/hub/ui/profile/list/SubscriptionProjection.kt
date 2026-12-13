package com.niefigger.hub.ui.profile.list

import com.niefigger.hub.database.*

/** Main lists only. Route pickers, storage operations and runtime use the original group. */
internal class SubscriptionProjection(private val links: Map<Long, Long>, private val owners: List<ProxyEntity>) {
    companion object {
        fun read() = UserAutoSelectStore.linkedProfiles().let { SubscriptionProjection(it.links, it.owners) }

        fun rows(source: Long) = UserAutoSelectStore.linkedProfiles(source).let {
            SubscriptionProjection(it.links, it.owners).profiles(source, it.stored)
        }
    }

    fun profiles(id: Long, stored: List<ProxyEntity>): List<ProxyEntity> =
        owners.filter { links[it.id] == id } + stored.filterNot { it.id in links }

    fun count(id: Long, stored: Long) = stored - owners.count { it.groupId == id } + owners.count { links[it.id] == id }

    fun visible(groups: List<ProxyGroup>, stored: (Long) -> Long): List<ProxyGroup> = groups.filter { group ->
        !(group.ungrouped || owners.any { it.groupId == group.id }) || count(group.id, stored(group.id)) > 0
    }
}
