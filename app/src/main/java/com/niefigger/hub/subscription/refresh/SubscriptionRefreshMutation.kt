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
    // Only numeric row IDs and counts are exposed to subscription diagnostics.
    val providerMembers = linkedMapOf<Long, Int>()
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
            val provider = bean as? com.niefigger.hub.fmt.internal.AutoSelectBean
            val identify = provider != null && entity?.uuid.isNullOrEmpty()
            val id: Long
            if (entity == null) {
                val row = ProxyEntity(groupId = proxyGroup.id, userOrder = order).putBean(bean)
                if (identify) row.uuid = java.util.UUID.randomUUID().toString()
                id = addProxy(row)
                changed++
                changedIds.add(id)
                added.add(bean.displayName())
            } else {
                id = entity.id
                if (identify) entity.uuid = java.util.UUID.randomUUID().toString()
                val oldName = entity.displayName()
                val modified = SubscriptionRefreshPolicy.applyMatchedUpdate(entity, bean)
                if (modified) {
                    changed++
                    changedIds.add(entity.id)
                    updated[oldName] = bean.displayName()
                }
                if (modified || identify || entity.userOrder != order) {
                    if (entity.userOrder != order) reordered = true
                    entity.userOrder = order
                    toUpdate.add(entity)
                }
            }
            if (provider != null) providerMembers[id] =
                org.json.JSONObject(provider.definition).getJSONArray("members").length()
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
