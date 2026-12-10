package com.niefigger.hub.database

import com.niefigger.hub.fmt.socks.SOCKSBean
import org.junit.Assert.*
import org.junit.Test

class ProfileTestResultPersistenceTest {
    private fun bean(address: String) = SOCKSBean().apply {
        initializeDefaultValues()
        serverAddress = address
        serverPort = 1080
    }

    private fun profile() = ProxyEntity(id = 7L, groupId = 2L, type = ProxyEntity.TYPE_SOCKS,
        socksBean = bean("example.org"), userOrder = 4L, rx = 99L, tx = 88L)

    @Test fun equivalentConfigurationWritesOnlyTestMetadataAfterRead() {
        val row = profile()
        val calls = mutableListOf<String>()
        assertTrue(ProfileTestResultPersistence.storeIfCurrent(
            7L, 2L, row.type, row.requireBean().clone(), 1, 34, null,
            { calls.add("read:$it"); row },
            { id, group, status, ping, error ->
                calls.add("write:$id:$group:$status:$ping:$error"); 1
            }))
        assertEquals(listOf("read:7", "write:7:2:1:34:null"), calls)
        assertEquals(99L, row.rx)
        assertEquals(88L, row.tx)
        assertEquals(4L, row.userOrder)
    }

    @Test fun deletedMovedOrChangedTypeRejectsBeforeReadingBean() {
        val row = profile()
        for (latest in listOf(null, row.copy(groupId = 3L, socksBean = null),
            row.copy(type = -1, socksBean = null))) {
            assertFalse(ProfileTestResultPersistence.storeIfCurrent(
                7L, 2L, row.type, row.requireBean().clone(), 1, 34, null,
                { latest }, { _, _, _, _, _ -> error("unexpected write") }))
        }
    }

    @Test fun changedBeanRejectsStaleTestResult() {
        val row = profile()
        val tested = row.requireBean().clone()
        row.socksBean = bean("changed.example.org")
        assertFalse(ProfileTestResultPersistence.storeIfCurrent(
            row.id, row.groupId, row.type, tested, 1, 34, null,
            { row }, { _, _, _, _, _ -> error("unexpected write") }))
    }

    @Test fun freshTrafficAndOrderDoNotInvalidateConfigurationMatch() {
        val original = profile()
        val latest = original.copy(rx = 1000L, tx = 2000L, userOrder = 9L, ping = 55)
        assertTrue(ProfileTestResultPersistence.storeIfCurrent(
            7L, 2L, original.type, original.requireBean().clone(), 2, 0, "timeout",
            { latest }, { id, group, status, ping, error ->
                assertEquals(7L, id)
                assertEquals(2L, group)
                assertEquals(2, status)
                assertEquals(0, ping)
                assertEquals("timeout", error)
                1
            }))
    }

    @Test fun affectedRowCountControlsWhetherNotificationIsAllowed() {
        val row = profile()
        for (count in listOf(-1, 0, 1, 2)) {
            assertEquals(count > 0, ProfileTestResultPersistence.storeIfCurrent(
                7L, 2L, row.type, row.requireBean().clone(), 1, 34, null,
                { row }, { _, _, _, _, _ -> count }))
        }
    }

    @Test fun readAndWriteFailuresPropagateWithoutSecondAttempt() {
        val row = profile()
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching {
            ProfileTestResultPersistence.storeIfCurrent(
                7L, 2L, row.type, row.requireBean().clone(), 1, 34, null,
                { throw failure }, { _, _, _, _, _ -> error("unexpected write") })
        }.exceptionOrNull())
        var writes = 0
        assertSame(failure, runCatching {
            ProfileTestResultPersistence.storeIfCurrent(
                7L, 2L, row.type, row.requireBean().clone(), 1, 34, null,
                { row }, { _, _, _, _, _ -> writes++; throw failure })
        }.exceptionOrNull())
        assertEquals(1, writes)
    }
}
