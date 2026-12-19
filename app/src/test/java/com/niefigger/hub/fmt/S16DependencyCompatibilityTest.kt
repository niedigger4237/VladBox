package com.niefigger.hub.fmt

import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class S16DependencyCompatibilityTest {
    @Test
    fun syntheticProfileJsonRoundTrip() {
        val original = JsonParser.parseString(
            """{"type":"wireguard","server":"192.0.2.1","server_port":51820,"addresses":["10.0.0.2/32"],"enabled":false,"counter":9007199254740993,"nested":{"text":"тест"}}"""
        )
        val decoded = JsonParser.parseString(Gson().toJson(original))
        assertEquals(original, decoded)
        assertEquals("9007199254740993", decoded.asJsonObject.get("counter").asString)
    }

    @Test
    fun stateFlowObservationAndCancellation() = runBlocking {
        val state = MutableStateFlow(0)
        val observed = CompletableDeferred<Int>()
        val worker = launch {
            observed.complete(state.first { it == 1 })
            state.first { it == 2 }
        }
        state.value = 1
        assertEquals(1, observed.await())
        worker.cancelAndJoin()
        assertTrue(worker.isCancelled)
    }
}
