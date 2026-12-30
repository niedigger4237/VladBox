package com.niefigger.hub.database

import java.util.concurrent.Callable

import com.niefigger.hub.data.group.GroupPersistence
import com.niefigger.hub.GroupType
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.bg.SubscriptionUpdater

object GroupManager {

    interface Listener {
        suspend fun groupAdd(group: ProxyGroup)
        suspend fun groupUpdated(group: ProxyGroup)

        suspend fun groupRemoved(groupId: Long)
        suspend fun groupUpdated(groupId: Long)
    }

    interface Interface {
        suspend fun confirm(message: String): Boolean
        suspend fun alert(message: String)
        suspend fun onUpdateSuccess(
            group: ProxyGroup,
            changed: Int,
            added: List<String>,
            updated: Map<String, String>,
            deleted: List<String>,
            duplicate: List<String>,
            byUser: Boolean,
            loopbackCount: Int = 0,
            selectionNotice: String? = null
        )

        suspend fun onUpdateFailure(group: ProxyGroup, message: String)
    }

    private val listeners = ArrayList<Listener>()
    var userInterface: Interface? = null

    suspend fun iterator(what: suspend Listener.() -> Unit) {
        synchronized(listeners) {
            listeners.toList()
        }.forEach { listener ->
            what(listener)
        }
    }

    fun addListener(listener: Listener) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }

    suspend fun clearGroup(groupId: Long) {
        val removed = GroupRemoval.clear(groupId)
        NieFiggerHub.notifySelectorChanged(listOf(groupId), removed)
        iterator { groupUpdated(groupId) }
    }

    fun rearrange(groupId: Long) {
        GroupPersistence.rearrange(groupId,
            read = { HubDatabase.proxyDao.getByGroup(it) },
            write = { HubDatabase.proxyDao.updateProxy(it) },
        )
    }

    suspend fun postUpdate(group: ProxyGroup) {
        iterator { groupUpdated(group) }
    }

    suspend fun postUpdate(groupId: Long) {
        postUpdate(HubDatabase.groupDao.getById(groupId) ?: return)
    }

    suspend fun postReload(groupId: Long) {
        iterator { groupUpdated(groupId) }
    }

    private fun <T> saveGroup(group: ProxyGroup, write: () -> T): T =
        com.niefigger.hub.bg.root.RootBootInputs.fenceTransaction {
            HubDatabase.instance.runInTransaction(Callable {
                if (group.frontProxy > 0 || group.landingProxy > 0 || group.isSelector || group.type != com.niefigger.hub.GroupType.BASIC) {
                    val members = if (group.id == 0L) emptyList() else HubDatabase.proxyDao.getByGroup(group.id)
                    AutoSelectTopologyPolicy.requireGroup(group, members.map { it.requireBean() }) {
                        HubDatabase.proxyDao.getById(it)
                    }
                }
                write()
            })
        }

    suspend fun createGroup(group: ProxyGroup): ProxyGroup {
        saveGroup(group) {
            GroupPersistence.create(group,
                nextOrder = { HubDatabase.groupDao.nextOrder() },
                insert = { HubDatabase.groupDao.createGroup(it) },
            )
        }
        iterator { groupAdd(group) }
        if (group.type == GroupType.SUBSCRIPTION) {
            SubscriptionUpdater.reconfigureUpdater()
        }
        return group
    }

    suspend fun updateGroup(group: ProxyGroup) {
        if (saveGroup(group) {
            val latest = HubDatabase.groupDao.getById(group.id)
            if (group.subscription != null && latest?.subscription != null &&
                group.subscription?.generalSelection != latest.subscription?.generalSelection)
                throw AutoSelectTopologyConflict()
            GroupPersistence.update(group,
                read = { HubDatabase.groupDao.getById(it) },
                write = { HubDatabase.groupDao.updateGroup(it) },
            )
        }) NieFiggerHub.notifySelectorChanged(listOf(group.id))
        iterator { groupUpdated(group) }
        if (group.type == GroupType.SUBSCRIPTION) {
            SubscriptionUpdater.reconfigureUpdater()
        }
    }

    suspend fun deleteGroup(groupId: Long) {
        publishDeletion(setOf(groupId), GroupRemoval.delete(groupId))
    }

    suspend fun deleteGroup(group: List<ProxyGroup>) {
        val ids = group.map { it.id }
        publishDeletion(ids.toSet(), GroupRemoval.delete(group, ids))
    }

    private suspend fun publishDeletion(groups: Set<Long>, removed: GroupRemoval.Deletion) {
        try {
            NieFiggerHub.notifySelectorChanged(groups + removed.reload, removed.ids)
            for (id in groups) iterator { groupRemoved(id) }
            for (id in removed.reload) postReload(id)
        } finally {
            SubscriptionUpdater.reconfigureUpdater()
        }
    }
}
