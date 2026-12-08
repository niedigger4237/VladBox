package com.niefigger.hub.database

/** Persist list edits without manager events: the adapters own notification and undo delivery. */
internal object ProfileGroupListPersistence {
    data class ProfileOrderEdit(val id: Long, val groupId: Long, val order: Long)
    data class GroupOrderEdit(val id: Long, val order: Long)

    fun saveProfileOrder(edits: List<ProfileOrderEdit>) =
        writeProfileOrder(edits) { id, groupId, order -> HubDatabase.proxyDao.updateUserOrder(id, groupId, order) }

    fun saveGroupOrder(edits: List<GroupOrderEdit>) =
        writeGroupOrder(edits) { id, order -> HubDatabase.groupDao.updateUserOrder(id, order) }

    internal fun writeProfileOrder(edits: List<ProfileOrderEdit>, write: (Long, Long, Long) -> Unit) {
        edits.forEach { write(it.id, it.groupId, it.order) }
    }

    internal fun writeGroupOrder(edits: List<GroupOrderEdit>, write: (Long, Long) -> Unit) {
        edits.forEach { write(it.id, it.order) }
    }

    fun restoreProfiles(actions: List<Pair<Int, ProxyEntity>>) =
        restoreProfileRows(actions) { HubDatabase.proxyDao.addProxy(it) }

    /** Profiles were already deleted; restore the original entities without allocating new IDs. */
    internal fun restoreProfileRows(actions: List<Pair<Int, ProxyEntity>>, insert: (ProxyEntity) -> Unit) {
        for ((_, item) in actions) {
            insert(item)
        }
    }
}
