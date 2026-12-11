package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.GroupType
import com.niefigger.hub.data.group.GroupPersistence
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup

/** Invoked only inside the caller's Room transaction, after successful preparation. */
internal object SubscriptionInitialPersistence {
    fun insert(
        group: ProxyGroup,
        prepared: SubscriptionRefreshPolicy.Prepared,
        mutation: SubscriptionRefreshMutation,
        nextOrder: () -> Long?,
        insertGroup: (ProxyGroup) -> Long,
        insertProfile: (ProxyEntity) -> Long,
        countByGroup: (Long) -> Long,
    ) {
        require(group.id == 0L && group.type == GroupType.SUBSCRIPTION && group.subscription != null)
        require(prepared.beans.isNotEmpty())
        val plan = SubscriptionRefreshPolicy.match(emptyList(), prepared.beans)
        GroupPersistence.create(group, nextOrder, insertGroup)
        check(group.id > 0L)
        mutation.apply(group, plan, emptyList(),
            addProxy = insertProfile,
            updateProxy = { error("New group cannot contain existing profiles") },
            deleteProxy = { error("New group cannot contain removed profiles") },
            countByGroup = countByGroup)
    }
}
