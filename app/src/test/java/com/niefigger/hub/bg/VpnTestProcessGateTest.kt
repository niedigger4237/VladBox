package com.niefigger.hub.bg

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class VpnTestProcessGateTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun startupDrainsAllTestsAndBlocksNewAdmission() = runBlocking {
        val gate = VpnTestProcessGate(folder.newFolder())
        val first = checkNotNull(gate.tryTest())
        val second = checkNotNull(gate.tryTest())
        val startup = async(start = CoroutineStart.UNDISPATCHED) { gate.acquireStartup() }
        assertNull(gate.tryTest())
        first.close()
        first.close() // idempotent lease
        assertFalse(startup.isCompleted)
        second.close()
        val lease = withTimeout(2_000) { startup.await() }
        try {
            assertNull(gate.tryTest())
        } finally {
            lease.close()
        }
        checkNotNull(gate.tryTest()).close()
    }

    @Test fun cancelledStartupReleasesAdmissionWithoutDroppingTestLease() = runBlocking {
        val gate = VpnTestProcessGate(folder.newFolder())
        val first = checkNotNull(gate.tryTest())
        try {
            val startup = async(start = CoroutineStart.UNDISPATCHED) { gate.acquireStartup() }
            assertNull(gate.tryTest())
            startup.cancelAndJoin()
            checkNotNull(gate.tryTest()).close()
        } finally { first.close() }
        gate.acquireStartup().close()
    }

    @Test fun timeoutDoesNotAdmitStartupOrLeakTurnstile() = runBlocking {
        val gate = VpnTestProcessGate(folder.newFolder())
        val first = checkNotNull(gate.tryTest())
        try {
            try {
                gate.acquireStartup(50).close()
                fail("startup admitted despite active test")
            } catch (_: IOException) { }
            checkNotNull(gate.tryTest()).close()
        } finally { first.close() }
        gate.acquireStartup().close()
    }

    @Test fun queuedTestResumesOnlyAfterStartupRelease() = runBlocking {
        val gate = VpnTestProcessGate(folder.newFolder())
        val startup = gate.acquireStartup()
        val test = async(start = CoroutineStart.UNDISPATCHED) { gate.acquireTest() }
        assertFalse(test.isCompleted)
        startup.close()
        withTimeout(2_000) { test.await() }.close()
    }
}
