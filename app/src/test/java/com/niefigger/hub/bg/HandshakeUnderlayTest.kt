package com.niefigger.hub.bg

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class HandshakeUnderlayTest {
    @Test fun missingSnapshotSuspendsUntilFirstCallbackWithoutBlockingMain() = runBlocking {
        for (cancel in listOf(false, true)) {
            val session = HandshakeUnderlay<String>()
            val started = async { session.prepare({ null }) { it == "cell" } }
            yield()
            assertFalse(started.isCompleted)
            if (cancel) session.invalidate()
            session.observe("cell")
            assertEquals(if (cancel) null else "cell", started.await())
        }
    }

    @Test fun coldStartBeforeQueuedCallbackDoesNotRequirePreviousVpn() = runBlocking {
        val session = HandshakeUnderlay<String>()
        val callback = { session.observe("wifi") }
        assertNull(session.network)
        assertEquals("wifi", session.prepare({ "wifi" }) { it == "wifi" })
        assertTrue(callback())
        assertEquals("wifi", session.network)
    }

    @Test fun observationWinsOverSnapshotAndCannotSwitchOncePinned() {
        val session = HandshakeUnderlay<String>()
        session.observe("cell")
        assertEquals("cell", session.pin({ error("late snapshot") }) { true })
        assertFalse(session.observe("wifi"))
        assertFalse(session.observe("cell"))
        assertNull(session.network)
    }

    @Test fun lossOrVpnCannotBecomePhysicalByFallback() {
        for (value in listOf("vpn", null)) {
            val session = HandshakeUnderlay<String>()
            session.observe(value)
            assertNull(session.pin({ error("stale default") }) { it == "wifi" })
            assertFalse(session.observe("wifi"))
        }
        assertNull(HandshakeUnderlay<String>().pin({ null }) { true })
        assertNull(HandshakeUnderlay<String>().pin({ "vpn" }) { false })
    }

    @Test fun stopOrHandoverInvalidatesWorkerEvenWhenSameNetworkReturns() {
        for (stop in listOf(false, true)) {
            val session = HandshakeUnderlay<String>()
            session.pin({ "wifi" }) { true }
            val result = AtomicReference<String?>("stale")
            val started = CountDownLatch(1)
            val resume = CountDownLatch(1)
            val worker = thread {
                if (session.network == "wifi") started.countDown()
                if (resume.await(2, TimeUnit.SECONDS)) result.set(session.network)
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            if (stop) session.invalidate() else session.observe(null)
            session.observe("wifi")
            resume.countDown()
            worker.join(2500)
            assertFalse(worker.isAlive)
            assertNull(result.get())
        }
    }
}
