package com.niefigger.hub.config.wireguard.proton

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProtonWarpProbeTest {
    private val outer = """{"endpoints":[{"type":"wireguard","tag":"proxy","amnezia":{}}],"route":{"final":"proxy"}}"""
    private val chain = """{"endpoints":[{"type":"wireguard","tag":"warp-outer","amnezia":{}},{"type":"wireguard","tag":"proxy","detour":"warp-outer"}],"route":{"final":"proxy"}}"""
    private val prepared = ProtonMasqueChain.Prepared(outer, chain)

    @Test fun testsBothHopsAndAddsOnlyProbeDns() = runBlocking {
        val configs = mutableListOf<JSONObject>()
        val result = ProtonWarpProbe.verify(prepared) { raw ->
            configs += JSONObject(raw)
            if (configs.size == 1) 40 else 85
        }
        assertEquals(40, result.outerMs)
        assertEquals(85, result.endToEndMs)
        assertEquals(2, configs.size)
        for (config in configs) {
            assertEquals("proxy", config.getJSONObject("dns").getJSONArray("servers")
                .getJSONObject(0).getString("detour"))
            assertFalse(config.has("inbounds"))
        }
        assertFalse(JSONObject(prepared.chainJson).has("dns"))
    }

    @Test fun outerFailureStopsChainAndRedactsNativeError() = runBlocking {
        var calls = 0
        try {
            ProtonWarpProbe.verify(prepared) { calls++; error("private-key-secret") }
            fail("Expected failure")
        } catch (e: ProtonWarpProbe.Failure) {
            assertEquals(ProtonWarpProbe.Stage.WARP, e.stage)
            assertFalse(e.toString().contains("private-key-secret"))
        }
        assertEquals(1, calls)
    }

    @Test fun chainFailureIsNotReportedAsWarpFailure() = runBlocking {
        var calls = 0
        try {
            ProtonWarpProbe.verify(prepared) { if (++calls == 1) 30 else 0 }
            fail("Expected failure")
        } catch (e: ProtonWarpProbe.Failure) {
            assertEquals(ProtonWarpProbe.Stage.PROTON, e.stage)
        }
        assertEquals(2, calls)
    }

    @Test fun rejectsDirectFallbackAndPreservesCancellation() = runBlocking {
        val unsafe = JSONObject(outer).put("outbounds", org.json.JSONArray()
            .put(JSONObject().put("type", "direct").put("tag", "direct")))
        assertTrue(runCatching { ProtonWarpProbe.config(unsafe.toString(), ProtonWarpProbe.Stage.WARP) }.isFailure)
        try {
            ProtonWarpProbe.verify(prepared) { throw CancellationException("cancelled") }
            fail("Expected cancellation")
        } catch (_: CancellationException) {}
    }
}
