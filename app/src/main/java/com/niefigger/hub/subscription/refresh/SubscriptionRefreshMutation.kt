package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup

/** Apply an admitted refresh plan inside the caller's existing Room transaction.
 * One accumulator per refresh; the caller publishes results only after commit.
 */
internal class SubscriptionRefreshMutation {
    val added = mutableListOf<String>()
    val updated = linkedMapOf<String, String>()
    val deleted = mutableListOf<String>()
    val changedIds = mutableListOf<Long>()
    val deletedIds = mutableSetOf<Long>()
    var changed = 0
    var reordered = false

    fun apply(
        proxyGroup: ProxyGroup,
        plan: SubscriptionRefreshPolicy.Plan,
        localChains: List<ProxyEntity>,
        addProxy: (ProxyEntity) -> Long,
        updateProxy: (List<ProxyEntity>) -> Unit,
        deleteProxy: (List<ProxyEntity>) -> Unit,
        countByGroup: (Long) -> Long,
    ) {
        val toUpdate = ArrayList<ProxyEntity>()
        for ((index, entry) in plan.entries.withIndex()) {
            val order = index + 1L
            val bean = entry.bean
            val entity = entry.previous
            if (entity == null) {
                val newId = addProxy(
                    ProxyEntity(groupId = proxyGroup.id, userOrder = order).putBean(bean))
                changed++
                changedIds.add(newId)
                added.add(bean.displayName())
            } else {
                val oldName = entity.displayName()
                val modified = SubscriptionRefreshPolicy.applyMatchedUpdate(entity, bean)
                if (modified) {
                    changed++
                    changedIds.add(entity.id)
                    updated[oldName] = bean.displayName()
                }
                if (modified || entity.userOrder != order) {
                    if (entity.userOrder != order) reordered = true
                    entity.userOrder = order
                    toUpdate.add(entity)
                }
            }
        }
        // Local chain definitions are not subscription entries.
        for ((index, entity) in localChains.withIndex()) {
            val order = plan.entries.size + index + 1L
            if (entity.userOrder != order) {
                reordered = true
                entity.userOrder = order
                toUpdate.add(entity)
            }
        }
        if (toUpdate.isNotEmpty()) updateProxy(toUpdate)
        if (plan.removed.isNotEmpty()) deleteProxy(plan.removed)
        for (entity in plan.removed) {
            deleted.add(entity.displayName())
            deletedIds.add(entity.id)
            changedIds.add(entity.id)
            changed++
        }
        check(countByGroup(proxyGroup.id) ==
            (plan.entries.size + localChains.size).toLong()) { "Subscription profile count mismatch" }
    }
}
