package com.niefigger.hub.database

/** Persist list edits without manager events: the adapters own notification and undo delivery. */
internal object ProfileGroupListPersistence {
    fun saveProfileOrder(updated: MutableMap<Long, ProxyEntity>) =
        writeProfileOrder(updated) { id, groupId, order -> HubDatabase.proxyDao.updateUserOrder(id, groupId, order) }

    fun saveGroupOrder(updated: MutableMap<Long, ProxyGroup>) =
        writeGroupOrder(updated) { id, order -> HubDatabase.groupDao.updateUserOrder(id, order) }

    internal fun writeProfileOrder(updated: MutableMap<Long, ProxyEntity>, write: (Long, Long, Long) -> Unit) =
        savePendingOrder(updated) { write(it.id, it.groupId, it.userOrder) }

    internal fun writeGroupOrder(updated: MutableMap<Long, ProxyGroup>, write: (Long, Long) -> Unit) =
        savePendingOrder(updated) { write(it.id, it.userOrder) }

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
