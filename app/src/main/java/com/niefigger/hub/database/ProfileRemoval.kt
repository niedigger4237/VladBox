package com.niefigger.hub.database

/** Remove profiles under the original dependency and boot fences, without publishing events. */
internal object ProfileRemoval {
    fun remove(ids: List<Long>): List<ProxyEntity> = RouteProfiles.withDependencyFence {
        removeWithinFence(ids,
            readProfiles = { HubDatabase.proxyDao.getEntities(it) },
            checkDependencies = { ProxyRemovalGuard.check(it) },
            deleteTransaction = { existing ->
                com.niefigger.hub.bg.root.RootBootInputs.change {
                    HubDatabase.instance.runInTransaction {
                        UserAutoSelectStore.markDeleted(existing)
                        requireDeletedCount(existing, HubDatabase.proxyDao.deleteProxy(existing))
                    }
                }
            },
            selectedProxy = { DataStore.selectedProxy },
            clearSelectedProxy = { DataStore.selectedProxy = 0L },
        )
    }

    /** Editor confirmation is bound to a particular profile and group at commit time. */
    fun removeBound(profileId: Long, groupId: Long): List<ProxyEntity> = RouteProfiles.withDependencyFence {
        val removed = com.niefigger.hub.bg.root.RootBootInputs.fenceTransaction {
            HubDatabase.instance.runInTransaction(java.util.concurrent.Callable {
                removeBoundWithinTransaction(profileId, groupId,
                    read = { HubDatabase.proxyDao.getById(it) },
                    checkDependencies = { ProxyRemovalGuard.check(it) },
                    delete = { UserAutoSelectStore.markDeleted(it); HubDatabase.proxyDao.deleteProxy(it) },
                )
            })
        }
        if (removed.any { it.id == DataStore.selectedProxy }) DataStore.selectedProxy = 0L
        removed
    }

    /** Read, validate dependencies and delete while the same Room transaction is held. */
    internal fun removeBoundWithinTransaction(
        profileId: Long, groupId: Long,
        read: (Long) -> ProxyEntity?,
        checkDependencies: (List<ProxyEntity>) -> Unit,
        delete: (List<ProxyEntity>) -> Int,
    ): List<ProxyEntity> {
        if (profileId == 0L) throw ProfileEditConflict()
        val current = read(profileId) ?: throw ProfileEditConflict()
        if (current.id != profileId || current.groupId != groupId) throw ProfileEditConflict()
        val rows = listOf(current)
        checkDependencies(rows)
        if (delete(rows) != 1) throw ProfileEditConflict()
        return rows
    }

    /** Called while the dependency fence is held; deletion callback owns commit. */
    internal fun removeWithinFence(
        ids: List<Long>,
        readProfiles: (List<Long>) -> List<ProxyEntity>,
        checkDependencies: (List<ProxyEntity>) -> Unit,
        deleteTransaction: (List<ProxyEntity>) -> Unit,
        selectedProxy: () -> Long,
        clearSelectedProxy: () -> Unit,
    ): List<ProxyEntity> {
        val existing = readProfiles(ids.distinct())
        checkDependencies(existing)
        if (existing.isNotEmpty()) {
            deleteTransaction(existing)
        }
        if (existing.any { it.id == selectedProxy() }) clearSelectedProxy()
        return existing
    }

    internal fun requireDeletedCount(existing: List<ProxyEntity>, deleted: Int) {
        check(deleted == existing.size) {
            "Proxy profiles changed during deletion"
        }
    }
}
