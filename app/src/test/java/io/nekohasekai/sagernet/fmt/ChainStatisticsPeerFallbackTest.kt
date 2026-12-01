package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class ChainStatisticsPeerFallbackTest {
    private val raw = """{"endpoints":[{"type":"wireguard","tag":"first","amnezia":{"s4":32}}],
        "outbounds":[{"type":"vless","tag":"exit","detour":"first"}],
        "experimental":{"clash_api":{"external_controller":"127.0.0.1:9090","secret":"test"}}}"""
    private fun chain(shared: Boolean = false) = ChainTrafficMapping(10L, "exit", listOf(
        ChainTrafficHop(1, 1L, "first", "AWG", "AWG", false, shared, null),
        ChainTrafficHop(2, 2L, "exit", "VLESS", "VLESS", false, false, ChainTrafficLink("first"))
    ))

    @Test fun directAwgIngressUsesPeerCountersAndExitKeepsRoutedPayload() {
        val chain = chain()
        val result = ChainStatisticsConfig.prepareRuntimeSession(raw, mapOf(10L to chain), true)
        assertEquals(ChainStatisticsConfig.Source(ChainStatisticsConfig.Kind.WIREGUARD_PEER, "wg-peer:first"),
            result.plan.source(chain, 0))
        assertEquals("route:exit", result.plan.source(chain, 1).key)
        val encoded = io.nekohasekai.sagernet.bg.proto.ChainStatisticsSnapshotPolicy.encodePlan(chain, result.plan)
        assertEquals(listOf(result.plan.source(chain, 0), result.plan.source(chain, 1)),
            io.nekohasekai.sagernet.bg.proto.ChainStatisticsSnapshotPolicy.decodePlan(encoded))
        val root = JsonParser.parseString(result.config).asJsonObject
        val endpoint = root.getAsJsonArray("endpoints")[0].asJsonObject
        assertEquals("wg-peer:first", endpoint.remove("nf_chain_peer_counter").asString)
        assertFalse(endpoint.has("nf_chain_counter"))
        root.getAsJsonObject("experimental").getAsJsonObject("clash_api").remove("nf_chain_routes")
        assertEquals(JsonParser.parseString(raw), root)
    }

    @Test fun sharedOrUnverifiedEndpointsAreNeverAttributedToOneChain() {
        for (pair in listOf(raw to chain(true), raw.replace("wireguard", "tuic") to chain(),
            raw.replace("\"first\",\"amnezia\"", "\"first\",\"detour\":\"other\",\"amnezia\"") to chain())) {
            val result = ChainStatisticsConfig.prepareRuntimeSession(pair.first, mapOf(10L to pair.second), true)
            assertTrue(result.plan.wireGuardPeers.isEmpty())
            assertEquals(ChainStatisticsConfig.Kind.UNAVAILABLE, result.plan.source(pair.second, 0).kind)
        }
        val external = ChainStatisticsConfig.prepareRuntimeSession(raw, mapOf(10L to chain()), false)
        assertEquals(raw, external.config)
    }

    @Test fun nextWireGuardBoundaryTakesPriorityOverOwnPeerCounters() {
        val chain = chain().copy(hops = listOf(chain().hops[0],
            chain().hops[1].copy(protocol = "WG")))
        val config = raw.replace("\"outbounds\":[{\"type\":\"vless\",\"tag\":\"exit\",\"detour\":\"first\"}]",
            "\"outbounds\":[]").replace("\"s4\":32}}]", "\"s4\":32}},{\"type\":\"wireguard\",\"tag\":\"exit\",\"detour\":\"first\"}]")
        val result = ChainStatisticsConfig.prepareRuntimeSession(config, mapOf(10L to chain), true)
        assertEquals("detour:exit", result.plan.source(chain, 0).key)
        assertTrue(result.plan.wireGuardPeers.isEmpty())
    }
}
