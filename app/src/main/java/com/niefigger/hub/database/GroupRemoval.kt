package com.niefigger.hub.database

/** Guarded group mutations. The caller publishes events and updates subscription scheduling. */
internal object GroupRemoval {
    fun clear(groupId: Long): List<Long> = RouteProfiles.withDependencyFence {
        val profiles = HubDatabase.proxyDao.getByGroup(groupId)
        ProxyRemovalGuard.check(profiles)
        HubDatabase.proxyDao.deleteAll(groupId)
        removedIds(profiles, { DataStore.selectedProxy }, { DataStore.selectedProxy = 0L })
    }

    fun delete(groupId: Long): List<Long> = RouteProfiles.withDependencyFence {
        val profiles = HubDatabase.proxyDao.getByGroup(groupId)
        ProxyRemovalGuard.check(profiles, setOf(groupId))
        com.niefigger.hub.bg.root.RootBootInputs.change {
            HubDatabase.instance.runInTransaction {
                HubDatabase.groupDao.deleteById(groupId)
                HubDatabase.proxyDao.deleteByGroup(groupId)
            }
        }
        removedIds(profiles, { DataStore.selectedProxy }, { DataStore.selectedProxy = 0L })
    }

    fun delete(group: List<ProxyGroup>, groupIds: List<Long>): List<Long> = RouteProfiles.withDependencyFence {
        val profiles = groupIds.distinct().flatMap { HubDatabase.proxyDao.getByGroup(it) }
        ProxyRemovalGuard.check(profiles, groupIds.toSet())
        com.niefigger.hub.bg.root.RootBootInputs.change {
            HubDatabase.instance.runInTransaction {
                HubDatabase.groupDao.deleteGroup(group)
                HubDatabase.proxyDao.deleteByGroup(groupIds.toLongArray())
            }
        }
        removedIds(profiles, { DataStore.selectedProxy }, { DataStore.selectedProxy = 0L })
    }

    /** The selection is read once after the deletion, including for an empty group. */
    internal fun removedIds(
        profiles: List<ProxyEntity>,
        selectedProxy: () -> Long,
        clearSelectedProxy: () -> Unit,
    ): List<Long> =
        profiles.map { it.id }.also {
            if (selectedProxy() in it) clearSelectedProxy()
        }
}
