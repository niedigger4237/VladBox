package com.niefigger.hub.database

import com.niefigger.hub.GroupType
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.bg.SubscriptionUpdater
import com.niefigger.hub.ktx.applyDefaultValues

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
            byUser: Boolean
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
        val removed = RouteProfiles.withDependencyFence {
            val profiles = HubDatabase.proxyDao.getByGroup(groupId)
            ProxyRemovalGuard.check(profiles)
            HubDatabase.proxyDao.deleteAll(groupId)
            profiles.map { it.id }.also {
                if (DataStore.selectedProxy in it) DataStore.selectedProxy = 0L
            }
        }
        NieFiggerHub.notifySelectorChanged(listOf(groupId), removed)
        iterator { groupUpdated(groupId) }
    }

    fun rearrange(groupId: Long) {
        val entities = HubDatabase.proxyDao.getByGroup(groupId)
        for (index in entities.indices) {
            entities[index].userOrder = (index + 1).toLong()
        }
        HubDatabase.proxyDao.updateProxy(entities)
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

    suspend fun createGroup(group: ProxyGroup): ProxyGroup {
        group.userOrder = HubDatabase.groupDao.nextOrder() ?: 1
        group.id = HubDatabase.groupDao.createGroup(group.applyDefaultValues())
        iterator { groupAdd(group) }
        if (group.type == GroupType.SUBSCRIPTION) {
            SubscriptionUpdater.reconfigureUpdater()
        }
        return group
    }

    suspend fun updateGroup(group: ProxyGroup) {
        val old = HubDatabase.groupDao.getById(group.id)
        HubDatabase.groupDao.updateGroup(group)
        if (old == null || old.isSelector != group.isSelector || old.frontProxy != group.frontProxy ||
            old.landingProxy != group.landingProxy || old.name != group.name)
            NieFiggerHub.notifySelectorChanged(listOf(group.id))
        iterator { groupUpdated(group) }
        if (group.type == GroupType.SUBSCRIPTION) {
            SubscriptionUpdater.reconfigureUpdater()
        }
    }

    suspend fun deleteGroup(groupId: Long) {
        val removed = RouteProfiles.withDependencyFence {
            val profiles = HubDatabase.proxyDao.getByGroup(groupId)
            ProxyRemovalGuard.check(profiles, setOf(groupId))
            com.niefigger.hub.bg.root.RootBootInputs.change {
                HubDatabase.instance.runInTransaction {
                    HubDatabase.groupDao.deleteById(groupId)
                    HubDatabase.proxyDao.deleteByGroup(groupId)
                }
            }
            profiles.map { it.id }.also {
                if (DataStore.selectedProxy in it) DataStore.selectedProxy = 0L
            }
        }
        NieFiggerHub.notifySelectorChanged(listOf(groupId), removed)
        iterator { groupRemoved(groupId) }
        SubscriptionUpdater.reconfigureUpdater()
    }

    suspend fun deleteGroup(group: List<ProxyGroup>) {
        val groupIds = group.map { it.id }
        val removed = RouteProfiles.withDependencyFence {
            val profiles = groupIds.distinct().flatMap { HubDatabase.proxyDao.getByGroup(it) }
            ProxyRemovalGuard.check(profiles, groupIds.toSet())
            com.niefigger.hub.bg.root.RootBootInputs.change {
                HubDatabase.instance.runInTransaction {
                    HubDatabase.groupDao.deleteGroup(group)
                    HubDatabase.proxyDao.deleteByGroup(groupIds.toLongArray())
                }
            }
            profiles.map { it.id }.also {
                if (DataStore.selectedProxy in it) DataStore.selectedProxy = 0L
            }
        }
        NieFiggerHub.notifySelectorChanged(groupIds, removed)
        for (proxyGroup in group) iterator { groupRemoved(proxyGroup.id) }
        SubscriptionUpdater.reconfigureUpdater()
    }

}