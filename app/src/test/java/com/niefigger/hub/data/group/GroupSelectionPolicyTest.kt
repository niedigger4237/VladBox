package com.niefigger.hub.data.group

import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.GroupType
import org.junit.Assert.*
import org.junit.Test

class GroupSelectionPolicyTest {
    @Test fun positiveStoredIdIsReturnedWithoutLookupOrWrite() {
        assertEquals(91L, GroupSelectionPolicy.currentGroupId(
            { 91L }, { error("unexpected list") }, { error("unexpected insert") }, { error("unexpected select") }))
    }

    @Test fun missingIdUsesFirstGroupAndSelectsAfterRead() {
        val calls = mutableListOf<String>()
        val result = GroupSelectionPolicy.currentGroupId(
            { calls.add("read"); -1L },
            { calls.add("list"); listOf(ProxyGroup(id = 8), ProxyGroup(id = 2)) },
            { error("unexpected insert") },
            { calls.add("select:$it") })
        assertEquals(8L, result)
        assertEquals(listOf("read", "list", "select:8"), calls)
    }

    @Test fun emptyGroupsCreateUngroupedAndWriteAssignedIdWithoutMutatingRowId() {
        lateinit var created: ProxyGroup
        val calls = mutableListOf<String>()
        val result = GroupSelectionPolicy.currentGroupId(
            { calls.add("read"); 0L }, { calls.add("list"); emptyList() },
            { created = it; calls.add("insert"); 42L },
            { calls.add("select:$it") })
        assertTrue(created.ungrouped)
        assertEquals(0L, created.id)
        assertEquals(42L, result)
        assertEquals(listOf("read", "list", "insert", "select:42"), calls)
    }

    @Test fun currentGroupReturnsExistingRowIdentityOrResolvesStaleId() {
        val group = ProxyGroup(id = 8)
        val calls = mutableListOf<String>()
        fun resolve(found: ProxyGroup?) = GroupSelectionPolicy.currentGroup(
            { calls.add("read"); 91L },
            { calls.add("lookup:$it"); found },
            { calls.add("list"); listOf(group) },
            { error("unexpected insert") },
            { calls.add("select:$it") })
        assertSame(group, resolve(group))
        assertEquals(listOf("read", "lookup:91"), calls)
        calls.clear()
        assertSame(group, resolve(null))
        assertEquals(listOf("read", "lookup:91", "list", "select:8"), calls)
    }

    @Test fun currentGroupCreatesAndReturnsAssignedRowBeforeSelection() {
        lateinit var created: ProxyGroup
        val calls = mutableListOf<String>()
        val result = GroupSelectionPolicy.currentGroup(
            { calls.add("read"); -1L }, { error("unexpected lookup") },
            { calls.add("list"); emptyList() },
            { created = it; calls.add("insert"); 44L },
            { assertEquals(44L, created.id); calls.add("select:$it") })
        assertSame(created, result)
        assertTrue(result.ungrouped)
        assertEquals(44L, result.id)
        assertEquals(listOf("read", "list", "insert", "select:44"), calls)
    }

    @Test fun importUsesCurrentBasicOrFirstBasicWithoutChangingSelection() {
        val basic = ProxyGroup(id = 3, type = GroupType.BASIC)
        val subscription = ProxyGroup(id = 4, type = GroupType.SUBSCRIPTION)
        assertEquals(3L, GroupSelectionPolicy.selectedGroupForImport(
            { basic }, { error("unexpected list") }))
        assertEquals(3L, GroupSelectionPolicy.selectedGroupForImport(
            { subscription }, { listOf(subscription, basic, ProxyGroup(id = 5)) }))
        assertTrue(runCatching {
            GroupSelectionPolicy.selectedGroupForImport({ subscription }, { listOf(subscription) })
        }.exceptionOrNull() is NullPointerException)
    }

    @Test fun insertFailureDoesNotSelectAndSelectionFailurePropagates() {
        val failure = IllegalStateException("fixture")
        val first = runCatching {
            GroupSelectionPolicy.currentGroupId({ -1L }, { emptyList() }, { throw failure },
                { error("unexpected select") })
        }
        assertSame(failure, first.exceptionOrNull())
        val second = runCatching {
            GroupSelectionPolicy.currentGroup({ -1L }, { error("unexpected lookup") },
                { listOf(ProxyGroup(id = 2)) }, { error("unexpected insert") }, { throw failure })
        }
        assertSame(failure, second.exceptionOrNull())
    }
}
