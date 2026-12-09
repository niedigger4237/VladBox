package com.niefigger.hub.ui.profile.list

import com.niefigger.hub.database.ProxyGroup
import org.junit.Assert.*
import org.junit.Test

class GroupPagerSelectionPolicyTest {
    @Test fun emptyDatabaseCreatesUngroupedThenReadsAgainBeforeCounting() {
        val calls = mutableListOf<String>()
        val created = ProxyGroup(id = 8L, ungrouped = true)
        var reads = 0
        val groups = GroupPagerSelectionPolicy.loadGroups(
            { calls.add("read"); if (reads++ == 0) emptyList() else listOf(created) },
            { calls.add("create"); assertTrue(it.ungrouped); assertEquals(0L, it.id) },
            { calls.add("count:$it"); 0L })
        assertEquals(listOf("read", "create", "read", "count:8"), calls)
        assertTrue(groups.isEmpty())
    }

    @Test fun onlyFirstUngroupedIsCountedAndEmptyOneIsHidden() {
        val basic = ProxyGroup(id = 2L)
        val first = ProxyGroup(id = 1L, ungrouped = true)
        val second = ProxyGroup(id = 3L, ungrouped = true)
        val source = listOf(basic, first, second)
        val calls = mutableListOf<Long>()
        val visible = GroupPagerSelectionPolicy.loadGroups(
            { source }, { error("unexpected create") }, { calls.add(it); 0L })
        assertEquals(listOf(basic, second), visible)
        assertEquals(listOf(1L), calls)
        assertEquals(listOf(basic, first, second), source)
        val nonempty = GroupPagerSelectionPolicy.loadGroups(
            { source }, { error("unexpected create") }, { 2L })
        assertEquals(source, nonempty)
        assertNotSame(source, nonempty)
    }

    @Test fun ordinaryGroupsDoNotReadCountsOrCreateRows() {
        val groups = listOf(ProxyGroup(id = 4L), ProxyGroup(id = 2L))
        assertEquals(groups, GroupPagerSelectionPolicy.loadGroups(
            { groups }, { error("unexpected create") }, { error("unexpected count") }))
    }

    @Test fun positiveSelectionUsesNewListEvenWhenIdIsMissing() {
        val groups = listOf(ProxyGroup(id = 4L), ProxyGroup(id = 2L))
        for ((id, expectedIndex) in listOf(2L to 1, 99L to -1)) {
            val indices = mutableListOf<Int>()
            assertTrue(GroupPagerSelectionPolicy.selectPage(groups, { id },
                { error("unexpected old groups") }, { error("unexpected read") },
                { error("unexpected write") }, { indices.add(it) }))
            assertEquals(listOf(expectedIndex), indices)
        }
    }

    @Test fun nonpositiveSelectionUsesOnlySinglePreviousGroupWithoutSettingPagerIndex() {
        val old = listOf(ProxyGroup(id = 7L))
        val new = listOf(ProxyGroup(id = 8L))
        for (stored in listOf(7L, 9L)) {
            val calls = mutableListOf<String>()
            assertFalse(GroupPagerSelectionPolicy.selectPage(new, { calls.add("selected"); 0L },
                { calls.add("old"); old }, { calls.add("stored"); stored },
                { calls.add("write:$it") }, { error("unexpected index") }))
            assertEquals(listOf("selected", "old", "old", "stored") +
                if (stored == 7L) emptyList() else listOf("write:7"), calls)
        }
    }

    @Test fun nonpositiveSelectionWithZeroOrMultiplePreviousGroupsDoesNotWrite() {
        for (old in listOf(emptyList(), listOf(ProxyGroup(id = 1L), ProxyGroup(id = 2L)))) {
            assertFalse(GroupPagerSelectionPolicy.selectPage(listOf(ProxyGroup(id = 7L)), { -1L },
                { old }, { error("unexpected read") }, { error("unexpected write") },
                { error("unexpected index") }))
        }
    }

    @Test fun failedCreationOrSelectionReadStopsSubsequentOperations() {
        val failure = IllegalStateException("fixture")
        var reads = 0
        assertSame(failure, runCatching {
            GroupPagerSelectionPolicy.loadGroups(
                { reads++; emptyList() }, { throw failure }, { error("unexpected count") })
        }.exceptionOrNull())
        assertEquals(1, reads)
        assertSame(failure, runCatching {
            GroupPagerSelectionPolicy.selectPage(emptyList(), { throw failure },
                { error("unexpected old groups") }, { error("unexpected stored read") },
                { error("unexpected write") }, { error("unexpected index") })
        }.exceptionOrNull())
    }
}
