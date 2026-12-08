package com.niefigger.hub.database

/** Persist list edits without manager events: the adapters own notification and undo delivery. */
internal object ProfileGroupListPersistence {
    fun saveProfileOrder(updated: MutableMap<Long, ProxyEntity>) =
        savePendingOrder(updated) { HubDatabase.proxyDao.updateProxy(it) }

    fun saveGroupOrder(updated: MutableMap<Long, ProxyGroup>) =
        savePendingOrder(updated) { HubDatabase.groupDao.updateGroup(it) }

    fun restoreProfiles(actions: List<Pair<Int, ProxyEntity>>) =
        restoreProfileRows(actions) { HubDatabase.proxyDao.addProxy(it) }

    /** Write each stable ID once in first-touch order; keep pending entries on failure. */
    internal fun <T> savePendingOrder(updated: MutableMap<Long, T>, write: (T) -> Unit) {
        updated.values.forEach(write)
        updated.clear()
    }

    /** Profiles were already deleted; restore the original entities without allocating new IDs. */
    internal fun restoreProfileRows(actions: List<Pair<Int, ProxyEntity>>, insert: (ProxyEntity) -> Unit) {
        for ((_, item) in actions) {
            insert(item)
        }
    }
}
