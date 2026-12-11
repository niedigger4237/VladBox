package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.GroupType
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test

class SubscriptionInitialPersistenceTest {
    private fun group() = ProxyGroup(type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean())

    @Test fun emptyPreparedSetNeverInsertsGroup() {
        val result = runCatching {
            SubscriptionInitialPersistence.insert(group(), SubscriptionRefreshPolicy.Prepared(emptyList(), emptyList()),
                SubscriptionRefreshMutation(), { error("Must not query order") },
                { error("Must not insert group") }, { error("Must not insert profile") }, { 0L })
        }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun profilesBelongToNewGroupAndCountIsChecked() {
        val group = group()
        val bean = VMessBean().apply {
            initializeDefaultValues()
            name = "Fixture"
            serverAddress = "example.org"
            serverPort = 443
        }
        val prepared = SubscriptionRefreshPolicy.Prepared(listOf(bean), emptyList())
        val rows = mutableListOf<ProxyEntity>()
        val mutation = SubscriptionRefreshMutation()
        SubscriptionInitialPersistence.insert(group, prepared, mutation, { 3L },
            { assertTrue(rows.isEmpty()); assertEquals(3L, it.userOrder); 42L },
            { rows.add(it); 73L }, { id -> rows.count { it.groupId == id }.toLong() })
        assertEquals(42L, group.id)
        assertEquals(42L, rows.single().groupId)
        assertEquals(1L, rows.single().userOrder)
        assertEquals(listOf(73L), mutation.changedIds)
    }
}
