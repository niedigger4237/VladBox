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
                        requireDeletedCount(existing, HubDatabase.proxyDao.deleteProxy(existing))
                    }
                }
            },
            selectedProxy = { DataStore.selectedProxy },
            clearSelectedProxy = { DataStore.selectedProxy = 0L },
        )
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
