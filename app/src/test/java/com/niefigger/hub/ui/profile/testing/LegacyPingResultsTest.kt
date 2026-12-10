package com.niefigger.hub.ui.profile.testing

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.socks.SOCKSBean
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class LegacyPingResultsTest {
    private fun profile(id: Long = 7L) = ProxyEntity(
        id = id, groupId = 2L, type = ProxyEntity.TYPE_SOCKS,
        socksBean = SOCKSBean().apply {
            initializeDefaultValues()
            serverAddress = "example.org"
            serverPort = 1080
        },
        status = 1, ping = 34, rx = 100L,
    )

    @Test fun completionRetainsTestedConfigurationAndScalarMetadataNotMutableRow() {
        val results = LegacyPingResults()
        val row = profile()
        val tested = row.requireBean().clone()
        results.record(row, tested)
        row.requireBean().serverAddress = "changed.example.org"
        row.groupId = 3L
        row.ping = 99
        row.status = 2
        row.error = "changed"
        val result = results.finish()!!.single()
        assertEquals(7L, result.profileId)
        assertEquals(2L, result.groupId)
        assertEquals(ProxyEntity.TYPE_SOCKS, result.type)
        assertEquals("example.org", result.testedBean.serverAddress)
        assertEquals(1, result.status)
        assertEquals(34, result.ping)
        assertNull(result.error)
    }

    @Test fun repeatedIdentityKeepsLatestPublishedMetadataInFirstTouchOrder() {
        val results = LegacyPingResults()
        val first = profile()
        val other = profile(8L)
        results.record(first, first.requireBean().clone())
        results.record(other, other.requireBean().clone())
        first.status = 3
        first.error = "failure"
        results.record(first, first.requireBean().clone())
        val completed = results.finish()!!
        assertEquals(listOf(7L, 8L), completed.map { it.profileId })
        assertEquals(3, completed.first().status)
        assertEquals("failure", completed.first().error)
    }

    @Test fun emptyCancellationClosesBatchAndLateResultIsIgnored() {
        val results = LegacyPingResults()
        assertEquals(emptyList<LegacyPingResults.Result>(), results.finish())
        val row = profile()
        results.record(row, row.requireBean().clone())
        assertNull(results.finish())
    }

    @Test fun cancellationAndCompletionHaveExactlyOneOwner() {
        val results = LegacyPingResults()
        val row = profile()
        results.record(row, row.requireBean().clone())
        val start = CountDownLatch(1)
        val first = AtomicReference<List<LegacyPingResults.Result>?>()
        val second = AtomicReference<List<LegacyPingResults.Result>?>()
        val workers = listOf(first, second).map { output ->
            Thread {
                start.await()
                output.set(results.finish())
            }.apply { start() }
        }
        start.countDown()
        workers.forEach { it.join(TimeUnit.SECONDS.toMillis(5)); assertFalse(it.isAlive) }
        val winners = listOfNotNull(first.get(), second.get())
        assertEquals(1, winners.size)
        assertEquals(7L, winners.single().single().profileId)
    }
}
