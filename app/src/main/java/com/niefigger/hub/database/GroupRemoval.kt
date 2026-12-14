package com.niefigger.hub.database

/** Guarded group mutations. The caller publishes events and updates subscription scheduling. */
internal object GroupRemoval {
    fun clear(groupId: Long): List<Long> = RouteProfiles.withDependencyFence {
        val profiles = HubDatabase.proxyDao.getByGroup(groupId)
        val linked = UserAutoSelectStore.linkedSources()
        val visible = profiles.filterNot { it.id in linked }
        ProxyRemovalGuard.check(visible)
        if (visible.isNotEmpty()) HubDatabase.proxyDao.deleteProxy(visible)
        removedIds(visible, { DataStore.selectedProxy }, { DataStore.selectedProxy = 0L })
    }

    data class Deletion(val ids: List<Long>, val reload: Set<Long>)

    fun delete(groupId: Long) = deleteGroups(setOf(groupId))

    fun delete(group: List<ProxyGroup>, groupIds: List<Long>): Deletion {
        val ids = groupIds.toSet()
        require(ids == group.map { it.id }.toSet())
        return deleteGroups(ids)
    }

    private fun deleteGroups(ids: Set<Long>): Deletion = RouteProfiles.withDependencyFence {
        com.niefigger.hub.bg.root.RootBootInputs.change {
            val (profiles, reload) = HubDatabase.instance.runInTransaction(java.util.concurrent.Callable {
                // Re-read the stored owner pointers under the same fence as refresh.
                val managed = ids.mapNotNull { id ->
                    val source = HubDatabase.groupDao.getById(id) ?: return@mapNotNull null
                    if (source.type != com.niefigger.hub.GroupType.SUBSCRIPTION || source.subscription == null)
                        return@mapNotNull null
                    UserAutoSelectStore.validatedGeneral(source)
                }.associateBy { it.id }
                val stored = ids.flatMap { HubDatabase.proxyDao.getByGroup(it) }
                // Keep the storage deletion guard for independent copies and manual owners.
                val attached = UserAutoSelectStore.linkedSources()
                require(stored.none { it.id in attached && it.id !in managed }) {
                    com.niefigger.hub.util.android.app.getString(com.niefigger.hub.R.string.as_sub_move_first)
                }
                val removed = (stored + managed.values).distinctBy { it.id }
                ProxyRemovalGuard.check(removed, ids)
                // Detached manual owners become visible in their storage groups too.
                val changed = attached.filterValues { it in ids }.keys.chunked(500)
                    .flatMap { HubDatabase.proxyDao.getEntities(it) }
                    .map { it.groupId }.toSet() - ids
                if (removed.isNotEmpty()) check(HubDatabase.proxyDao.deleteProxy(removed) == removed.size)
                ids.forEach { HubDatabase.groupDao.deleteById(it) }
                removed to changed
            })
            Deletion(removedIds(profiles, { DataStore.selectedProxy }, { DataStore.selectedProxy = 0L }), reload)
        }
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
