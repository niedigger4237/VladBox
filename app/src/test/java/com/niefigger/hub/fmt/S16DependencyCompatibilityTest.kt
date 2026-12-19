package com.niefigger.hub.fmt

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.niefigger.hub.SingBoxOptions.CustomSingBoxOption
import com.niefigger.hub.SingBoxOptions.DNSOptions
import com.niefigger.hub.SingBoxOptions.DNSServerOptions
import com.niefigger.hub.SingBoxOptions.MyOptions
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
    fun typedAndCustomOptionsPreserveNestedOverrides() {
        val options = MyOptions().apply {
            dns = DNSOptions().apply {
                final_ = "local"
                servers = listOf(DNSServerOptions().apply {
                    type = "local"
                    tag = "local"
                    _hack_config_map["strategy"] = "prefer_ipv4"
                    _hack_custom_config = """{"strategy":"ipv4_only"}"""
                })
            }
            outbounds = listOf(CustomSingBoxOption("""{"type":"direct","tag":"test"}""").apply {
                _hack_config_map["detour"] = "first"
                _hack_custom_config = """{"detour":"last"}"""
            })
        }
        val actual = Gson().toJsonTree(options.asMap())
        val expected = JsonParser.parseString(
            """{"dns":{"final":"local","servers":[{"type":"local","tag":"local","strategy":"ipv4_only"}]},"outbounds":[{"type":"direct","tag":"test","detour":"last"}]}"""
        )
        assertEquals(expected, actual)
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
