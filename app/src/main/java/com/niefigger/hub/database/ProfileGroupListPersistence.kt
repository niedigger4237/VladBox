package com.niefigger.hub.database

/** Persist list edits without manager events: the adapters own notification and undo delivery. */
internal object ProfileGroupListPersistence {
    fun saveProfileOrder(updated: MutableSet<ProxyEntity>) =
        savePendingOrder(updated) { HubDatabase.proxyDao.updateProxy(it) }

    fun saveGroupOrder(updated: MutableSet<ProxyGroup>) =
        savePendingOrder(updated) { HubDatabase.groupDao.updateGroup(it) }

    fun restoreProfiles(actions: List<Pair<Int, ProxyEntity>>) =
        restoreProfileRows(actions) { HubDatabase.proxyDao.addProxy(it) }

    /** Preserve individual writes, iteration order and the pending set on failure. */
    internal fun <T> savePendingOrder(updated: MutableSet<T>, write: (T) -> Unit) {
        updated.forEach(write)
        updated.clear()
    }

    /** Profiles were already deleted; restore the original entities without allocating new IDs. */
    internal fun restoreProfileRows(actions: List<Pair<Int, ProxyEntity>>, insert: (ProxyEntity) -> Unit) {
        for ((_, item) in actions) {
            insert(item)
        }
    }
}
