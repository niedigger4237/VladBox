package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.bg.observeSelectionValidity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class SelectionSessionTest {
    @Test fun simultaneousUpdatesReleaseObserverBeforeOneRebuild() = runBlocking {
        var released = false
        var restarts = 0
        val events = flow {
            try { repeat(100) { emit(Unit) } } finally { released = true }
        }
        observeSelectionValidity(events, { false }, { true }, { fail() }) {
            assertTrue(released)
            restarts++
        }
        assertEquals(1, restarts)
    }

    @Test fun stopWinsWhileValidationIsInFlight() = runBlocking {
        withTimeout(5000L) {
            val started = CompletableDeferred<Unit>()
            val blocked = CompletableDeferred<Boolean>()
            val watcher = launch {
                observeSelectionValidity(flowOf(Unit), {
                    started.complete(Unit)
                    blocked.await()
                }, { true }, { fail() }, { fail() })
            }
            started.await()
            watcher.cancelAndJoin()
            assertTrue(watcher.isCancelled)
        }
    }

    @Test fun obsoleteSessionCannotRestartNewOwner() = runBlocking {
        observeSelectionValidity(flowOf(Unit), { false }, { false }, { fail() }, { fail() })
        observeSelectionValidity(flowOf(Unit), { error("read failed") }, { false }, { fail() }, { fail() })
    }

    @Test fun invalidationFailureStopsWithoutRestartLoop() = runBlocking {
        var stopped = 0
        observeSelectionValidity(flowOf(Unit), { error("read failed") }, { true }, { stopped++ }, { fail() })
        assertEquals(1, stopped)
    }
}
