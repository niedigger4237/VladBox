package com.niefigger.hub.ui.profile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ProfileEditorSaveGateTest {
    @Test fun concurrentSaveIsIgnoredAndSuccessSealsGate() = runBlocking {
        withTimeout(5000) {
            val gate = ProfileEditorSaveGate()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val saves = AtomicInteger()
            val first = launch(Dispatchers.Default) {
                gate.run {
                    saves.incrementAndGet()
                    entered.complete(Unit)
                    release.await()
                }
            }
            try {
                entered.await()
                gate.run { saves.incrementAndGet() }
                assertEquals(1, saves.get())
            } finally {
                release.complete(Unit)
                first.join()
            }
            gate.run { saves.incrementAndGet() }
            assertEquals(1, saves.get())
        }
    }

    @Test fun failedSavePropagatesOriginalErrorAndAllowsRetry() = runBlocking {
        val gate = ProfileEditorSaveGate()
        val failure = IllegalStateException("serialize failed")
        val caught = try {
            gate.run { throw failure }
            null
        } catch (e: IllegalStateException) {
            e
        }
        assertSame(failure, caught)
        var saves = 0
        gate.run { saves++ }
        gate.run { saves++ }
        assertEquals(1, saves)
    }

    @Test fun cancellationReleasesAdmissionForRetry() = runBlocking {
        withTimeout(5000) {
            val gate = ProfileEditorSaveGate()
            val entered = CompletableDeferred<Unit>()
            val blocked = CompletableDeferred<Unit>()
            val first = launch {
                gate.run {
                    entered.complete(Unit)
                    blocked.await()
                }
            }
            entered.await()
            first.cancelAndJoin()
            var saved = false
            gate.run { saved = true }
            assertTrue(saved)
        }
    }

    @Test fun cancellationExceptionIsNotSwallowed() = runBlocking {
        val gate = ProfileEditorSaveGate()
        val failure = CancellationException("stop")
        val caught = try {
            gate.run { throw failure }
            null
        } catch (e: CancellationException) {
            e
        }
        assertSame(failure, caught)
    }

    @Test fun differentEditorInstancesHaveIndependentAdmission() = runBlocking {
        val first = ProfileEditorSaveGate()
        val second = ProfileEditorSaveGate()
        var saves = 0
        first.run { saves++ }
        second.run { saves++ }
        assertEquals(2, saves)
    }
}
