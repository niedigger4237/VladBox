package com.niefigger.hub.database

import com.niefigger.hub.GroupType
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import org.junit.Assert.*
import org.junit.Test

class ProfileEditorPersistenceTest {
    private fun bean(address: String = "example.org", label: String = "original") =
        SOCKSBean().apply {
            initializeDefaultValues()
            serverAddress = address
            serverPort = 1080
            name = label
        }

    private fun row() = ProxyEntity(id = 7L, groupId = 2L, type = ProxyEntity.TYPE_SOCKS,
        socksBean = bean(), rx = 10, tx = 20, userOrder = 3)

    @Test fun mergePreservesFreshMetadataAndOriginalRow() {
        val opened = row()
        val baseline = ProfileEditorPersistence.Baseline(opened)
        val latest = row().copy(rx = 99, tx = 88, userOrder = 12, status = 2,
            ping = 123, error = "timeout", uuid = "fresh")
        val edited = bean("edited.example.org", "new label")
        val calls = mutableListOf<String>()
        val result = ProfileEditorPersistence.saveWithinTransaction(baseline, edited,
            { calls.add("read:$it"); latest },
            { calls.add("write:${it.id}"); 1 })
        assertSame(latest, result.previous)
        assertNotSame(latest, result.updated)
        assertEquals(listOf("read:7", "write:7"), calls)
        assertEquals(latest.copy(socksBean = edited), result.updated)
        assertEquals("example.org", latest.requireBean().serverAddress)
        assertEquals("edited.example.org", result.updated.requireBean().serverAddress)
    }

    @Test fun baselineIsIndependentOfEditorBeanAndIncludesRawName() {
        val opened = row()
        val baseline = ProfileEditorPersistence.Baseline(opened)
        opened.requireBean().name = "new"
        opened.requireBean().customConfigJson = """{"edited":true}"""
        assertTrue(baseline.matches(row()))
        assertFalse(baseline.matches(row().apply { requireBean().name = "changed" }))
        assertFalse(baseline.matches(row().apply { requireBean().customConfigJson = """{"other":true}""" }))
    }

    @Test fun deletedMovedChangedTypeOrConfigurationCannotWrite() {
        val baseline = ProfileEditorPersistence.Baseline(row())
        val candidates = listOf(null, row().copy(id = 8L), row().copy(groupId = 3L),
            row().copy(type = ProxyEntity.TYPE_WG, socksBean = null),
            row().copy(socksBean = bean("changed.example.org")))
        for (current in candidates) {
            assertTrue(runCatching {
                ProfileEditorPersistence.saveWithinTransaction(baseline, bean(),
                    { current }, { error("unexpected write") })
            }.exceptionOrNull() is ProfileEditConflict)
        }
    }

    @Test fun unexpectedEditedTypeCannotWrite() {
        val baseline = ProfileEditorPersistence.Baseline(row())
        val edited = WireGuardBean().apply { initializeDefaultValues() }
        assertTrue(runCatching {
            ProfileEditorPersistence.saveWithinTransaction(baseline, edited,
                { row() }, { error("unexpected write") })
        }.exceptionOrNull() is ProfileEditConflict)
    }

    @Test fun missingAffectedRowIsConflict() {
        val baseline = ProfileEditorPersistence.Baseline(row())
        for (count in listOf(0, 2)) {
            assertTrue(runCatching {
                ProfileEditorPersistence.saveWithinTransaction(baseline, bean(), { row() }, { count })
            }.exceptionOrNull() is ProfileEditConflict)
        }
    }

    @Test fun readAndWriteFailuresPropagate() {
        val baseline = ProfileEditorPersistence.Baseline(row())
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching {
            ProfileEditorPersistence.saveWithinTransaction(baseline, bean(),
                { throw failure }, { error("unexpected write") })
        }.exceptionOrNull())
        assertSame(failure, runCatching {
            ProfileEditorPersistence.saveWithinTransaction(baseline, bean(), { row() }, { throw failure })
        }.exceptionOrNull())
    }

    @Test fun moveUsesFreshRowAndDoesNotApplyUnsavedBeanOrOldMetadata() {
        val latest = row().copy(socksBean = bean("fresh.example.org", "fresh"),
            rx = 91, tx = 82, userOrder = 9, status = 1, ping = 45, uuid = "fresh")
        val calls = mutableListOf<String>()
        val result = ProfileEditorPersistence.moveWithinTransaction(7L, 2L, 3L,
            { calls.add("profile:$it"); latest },
            { calls.add("group:$it"); ProxyGroup(id = it) },
            { calls.add("write:${it.groupId}"); 1 })
        assertSame(latest, result.previous)
        assertEquals(latest.copy(groupId = 3L), result.updated)
        assertSame(latest.requireBean(), result.updated.requireBean())
        assertEquals(2L, latest.groupId)
        assertEquals(listOf("profile:7", "group:2", "group:3", "write:3"), calls)
    }

    @Test fun deletedMovedOrSameGroupRejectedBeforeGroupReads() {
        for (current in listOf(null, row().copy(groupId = 4L), row().copy(id = 8L))) {
            assertTrue(runCatching {
                ProfileEditorPersistence.moveWithinTransaction(7L, 2L, 3L,
                    { current }, { error("unexpected group read") }, { error("unexpected write") })
            }.exceptionOrNull() is ProfileEditConflict)
        }
        assertTrue(runCatching {
            ProfileEditorPersistence.moveWithinTransaction(7L, 2L, 2L,
                { row() }, { error("unexpected group read") }, { error("unexpected write") })
        }.exceptionOrNull() is ProfileEditConflict)
    }

    @Test fun missingOrSubscriptionGroupRejectedWithoutWrite() {
        for (invalid in listOf(2L, 3L)) {
            for (missing in listOf(true, false)) {
                assertTrue(runCatching {
                    ProfileEditorPersistence.moveWithinTransaction(7L, 2L, 3L, { row() },
                        { id -> if (id != invalid) ProxyGroup(id = id)
                            else if (missing) null else ProxyGroup(id = id, type = GroupType.SUBSCRIPTION) },
                        { error("unexpected write") })
                }.exceptionOrNull() is ProfileEditConflict)
            }
        }
    }

    @Test fun moveRequiresExactlyOneAffectedRow() {
        for (count in listOf(0, 2)) {
            assertTrue(runCatching {
                ProfileEditorPersistence.moveWithinTransaction(7L, 2L, 3L,
                    { row() }, { ProxyGroup(id = it) }, { count })
            }.exceptionOrNull() is ProfileEditConflict)
        }
    }

    @Test fun moveGroupReadAndWriteFailuresPropagate() {
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching {
            ProfileEditorPersistence.moveWithinTransaction(7L, 2L, 3L,
                { row() }, { throw failure }, { error("unexpected write") })
        }.exceptionOrNull())
        assertSame(failure, runCatching {
            ProfileEditorPersistence.moveWithinTransaction(7L, 2L, 3L,
                { row() }, { ProxyGroup(id = it) }, { throw failure })
        }.exceptionOrNull())
    }

}
