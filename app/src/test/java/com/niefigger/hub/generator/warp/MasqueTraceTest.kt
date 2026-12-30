package com.niefigger.hub.generator.warp

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MasqueTraceTest {
    @Test fun classifyWithoutTreatingPublishedSessionsAsSuccess() {
        val trace = MasqueTrace()
        assertEquals(MasqueStage.CONNECTION, trace.failure("").stage)
        assertEquals(MasqueStage.HTTPS, trace.failure("2,2" + ",0".repeat(13)).stage)
        assertNull(trace.summary)
        assertNull(trace.observedHttp)
    }

    @Test fun observedOnly() {
        val wire = "2,2,0,1000000,0,1,0,0,0,0,0,0,0,0,0"
        assertEquals("MASQUE H2 · TCP 1 ms · TLS <1 ms", MasqueTrace.decode(wire))
        for (bad in listOf("", wire.dropLast(2), "3" + wire.drop(1), wire + ",secret",
            wire.replace("2,2,", "2,1,"), wire.replace("1000000", "-1"), "0".repeat(281))) {
            assertNull(MasqueTrace.decode(bad))
        }
    }

    @Test fun isolatedCandidates() = runBlocking {
        val results = listOf(2, 3).map { major ->
            async(MasqueTrace()) {
                val trace = currentCoroutineContext()[MasqueTrace]!!
                trace.accept("2,$major" + ",0".repeat(13))
                yield()
                trace.summary
            }
        }.awaitAll()
        assertEquals(listOf("MASQUE H2", "MASQUE H3"), results)
        assertNull(currentCoroutineContext()[MasqueTrace])
    }
}
