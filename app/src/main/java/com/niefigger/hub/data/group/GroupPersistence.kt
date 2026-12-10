package com.niefigger.hub.data.group

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.util.serialization.applyDefaultValues

/** Group persistence operations without selector, UI or scheduling side effects. */
internal object GroupPersistence {
    fun create(
        group: ProxyGroup,
        nextOrder: () -> Long?,
        insert: (ProxyGroup) -> Long,
    ) {
        group.userOrder = nextOrder() ?: 1
        group.id = insert(group.applyDefaultValues())
    }

    /** Return whether Selector must be notified, after the write. */
    fun update(
        group: ProxyGroup,
        read: (Long) -> ProxyGroup?,
        write: (ProxyGroup) -> Unit,
    ): Boolean {
        val old = read(group.id)
        write(group)
        return old == null || old.isSelector != group.isSelector || old.frontProxy != group.frontProxy ||
            old.landingProxy != group.landingProxy || old.name != group.name
    }

    fun rearrange(
        groupId: Long,
        read: (Long) -> List<ProxyEntity>,
        write: (List<ProxyEntity>) -> Unit,
    ) {
        val entities = read(groupId)
        for (index in entities.indices) {
            entities[index].userOrder = (index + 1).toLong()
        }
        write(entities)
    }
}
