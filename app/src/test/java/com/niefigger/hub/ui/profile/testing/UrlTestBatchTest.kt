package com.niefigger.hub.ui.profile.testing

import com.niefigger.hub.plugin.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException

class UrlTestBatchTest {
    private suspend fun outcome(test: suspend () -> Int) = UrlTestOutcome.probe(
        timeoutMessage = { "timeout" },
        refusedMessage = { "refused" },
        readableMessage = { it.message.orEmpty() },
        logControlFailure = { error("unexpected controller failure") },
        test = test,
    )

    @Test fun successAndFailureClassification() = runBlocking {
        assertEquals(UrlTestOutcome.Result(1, 42, null), outcome { 42 })
        assertEquals(UrlTestOutcome.Result(2, 0, "timeout"),
            outcome { throw Exception("wrapped", SocketTimeoutException()) })
        assertEquals(UrlTestOutcome.Result(2, 0, "refused"),
            outcome { throw Exception("ECONNREFUSED") })
        assertEquals(UrlTestOutcome.Result(3, 0, "TLS failure"),
            outcome { throw Exception("TLS failure") })
    }

    @Test fun pluginFailureTakesPriorityOverGenericClassification() = runBlocking {
        assertEquals(UrlTestOutcome.Result(2, 0, "ECONNREFUSED"),
            outcome { throw PluginManager.PluginNotFoundException("ECONNREFUSED") })
    }

    @Test fun cancellationPropagatesWithOriginalIdentity() = runBlocking {
        val failure = CancellationException("stop")
        val caught = try {
            outcome { throw failure }
            null
        } catch (e: CancellationException) {
            e
        }
        assertSame(failure, caught)
    }

    @Test fun messagesAreLazyAndOnlySelectedFailureIsRendered() = runBlocking {
        val calls = mutableListOf<String>()
        val result = UrlTestOutcome.probe(
            { calls.add("timeout"); "timeout" },
            { calls.add("refused"); "refused" },
            { calls.add("readable"); "other" },
            { calls.add("log") },
        ) { throw SocketTimeoutException() }
        assertEquals(UrlTestOutcome.Result(2, 0, "timeout"), result)
        assertEquals(listOf("timeout"), calls)
    }

    @Test fun workersConsumeEachEntryOnceAndRespectConfiguredConcurrency() = runBlocking {
        val visited = mutableListOf<Int>()
        var active = 0
        var peak = 0
        UrlTestBatch((1..9).toList()).run(3) { item ->
            active++
            peak = maxOf(peak, active)
            yield()
            visited.add(item)
            active--
        }
        assertEquals((1..9).toList(), visited.sorted())
        assertEquals(3, peak)
        assertEquals(0, active)
    }

    @Test fun emptyBatchAndZeroWorkersDoNotInvokeProcess() = runBlocking {
        UrlTestBatch(emptyList<Int>()).run(2) { error("unexpected item") }
        UrlTestBatch(listOf(1)).run(0) { error("unexpected worker") }
    }

    @Test fun cancellingParentStopsWorkerAndDoesNotDrainRemainingQueue() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val blocked = CompletableDeferred<Unit>()
        val visited = mutableListOf<Int>()
        var cleaned = false
        val job = launch {
            UrlTestBatch(listOf(1, 2, 3)).run(1) { item ->
                visited.add(item)
                try {
                    entered.complete(Unit)
                    blocked.await()
                } finally {
                    cleaned = true
                }
            }
        }
        entered.await()
        job.cancelAndJoin()
        assertEquals(listOf(1), visited)
        assertTrue(cleaned)
    }
}
