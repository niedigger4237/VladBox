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

    @Test fun rejectsDnsThatCouldEscapeOrRequireRecursiveBootstrap() {
        val valid = JSONObject("""{"servers":[{"type":"udp","tag":"dns","server":"10.2.0.1","server_port":53,"detour":"proxy"}],"final":"dns"}""")
        fun check(dns: JSONObject) = ProtonWarpProbe.config(
            JSONObject(chain).put("dns", dns).toString(), ProtonWarpProbe.Stage.PROTON)
        assertNotNull(check(valid))
        val mutations = listOf<(JSONObject) -> Unit>(
            { it.put("final", "missing") },
            { it.put("rules", org.json.JSONArray()) },
            { it.getJSONArray("servers").getJSONObject(0).put("server", "dns.example") },
            { it.getJSONArray("servers").getJSONObject(0).put("type", "local") },
            { it.getJSONArray("servers").getJSONObject(0).put("detour", "direct") },
            { it.getJSONArray("servers").getJSONObject(0).put("server_port", 53.5) },
            { it.getJSONArray("servers").getJSONObject(0).put("domain_resolver", "direct") },
            { it.getJSONArray("servers").put(JSONObject(it.getJSONArray("servers").getJSONObject(0).toString())) }
        )
        for (mutate in mutations) {
            val copy = JSONObject(valid.toString())
            mutate(copy)
            assertTrue(runCatching { check(copy) }.isFailure)
        }
        val ipv6 = JSONObject(valid.toString())
        ipv6.getJSONArray("servers").getJSONObject(0).put("server", "fd00::1")
        assertNotNull(check(ipv6))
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
