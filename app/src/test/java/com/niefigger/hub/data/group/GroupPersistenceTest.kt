package com.niefigger.hub.data.group

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.GroupType
import org.junit.Assert.*
import org.junit.Test

class GroupPersistenceTest {
    @Test fun createAssignsOrderBeforeDefaultsAndActualId() {
        val subscription = SubscriptionBean()
        val group = ProxyGroup(type = GroupType.SUBSCRIPTION, subscription = subscription)
        val calls = mutableListOf<String>()
        GroupPersistence.create(group,
            nextOrder = { calls.add("order"); assertEquals(0L, group.userOrder); 12L },
            insert = {
                calls.add("insert")
                assertSame(group, it)
                assertEquals(12L, it.userOrder)
                assertEquals(0L, it.id)
                assertNotNull(subscription.link)
                71L
            })
        assertEquals(listOf("order", "insert"), calls)
        assertEquals(71L, group.id)
        assertSame(subscription, group.subscription)
    }

    @Test fun createUsesFirstOrderAndPropagatesInsertFailure() {
        val group = ProxyGroup()
        val failure = IllegalStateException("insert failed")
        val actual = runCatching {
            GroupPersistence.create(group, { null }, {
                assertEquals(1L, it.userOrder)
                throw failure
            })
        }.exceptionOrNull()
        assertSame(failure, actual)
        assertEquals(0L, group.id)
        assertEquals(1L, group.userOrder)
    }

    @Test fun updateChecksSelectorFieldsAfterWrite() {
        val old = ProxyGroup(id = 7, name = "Fixture")
        val edits = listOf(
            old.copy(isSelector = true),
            old.copy(frontProxy = 12),
            old.copy(landingProxy = 13),
            old.copy(name = "Renamed")
        )
        for (group in edits) {
            val calls = mutableListOf<String>()
            assertTrue(GroupPersistence.update(group,
                { calls.add("read"); assertEquals(7L, it); old },
                { calls.add("write"); assertSame(group, it) }))
            assertEquals(listOf("read", "write"), calls)
        }
        assertTrue(GroupPersistence.update(old.copy(), { null }, {}))
        val same = old.copy()
        assertTrue(GroupPersistence.update(same, { old }, { it.isSelector = true }))
    }

    @Test fun unrelatedGroupFieldsDoNotTriggerSelector() {
        val old = ProxyGroup(id = 7, name = "Fixture")
        val group = old.copy(userOrder = 9, order = 2, ungrouped = true,
            type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean())
        var writes = 0
        assertFalse(GroupPersistence.update(group, { old }, { writes++; assertSame(group, it) }))
        assertEquals(1, writes)
    }

    @Test fun rearrangeRetainsIdentityAndWritesEvenEmptyList() {
        val rows = listOf(ProxyEntity(id = 8, groupId = 7, userOrder = 20),
            ProxyEntity(id = 2, groupId = 7, userOrder = 40))
        var writes = 0
        GroupPersistence.rearrange(7, { assertEquals(7L, it); rows }, {
            writes++
            assertSame(rows, it)
            assertEquals(listOf(8L, 2L), it.map { row -> row.id })
            assertEquals(listOf(1L, 2L), it.map { row -> row.userOrder })
        })
        val empty = emptyList<ProxyEntity>()
        GroupPersistence.rearrange(7, { empty }, { writes++; assertSame(empty, it) })
        assertEquals(2, writes)
    }
}
