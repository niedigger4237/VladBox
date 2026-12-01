package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

/** Config-level regression only: native packet paths and Android device
 * lifecycle require their separate host/device checks. */
class ChainStatisticsTransportRegressionTest {
    @Test fun statisticsPreserveTransportAndMultiplexOptions() {
        for (transport in listOf("hysteria2", "tuic", "vless", "trojan", "wireguard")) {
            for (tun in listOf(false, true)) {
                val wg = transport == "wireguard"
                val middle = if (wg) """{"tag":"exit","type":"wireguard","detour":"ingress","mtu":1280,"amnezia":{"s4":32}}"""
                    else """{"tag":"exit","type":"$transport","detour":"ingress","tls":{"enabled":true,"server_name":"example.test"}}"""
                val ingress = """{"tag":"ingress","type":"vless","multiplex":{"enabled":true,"protocol":"h2mux","max_connections":4}}"""
                val inbounds = if (tun) """[{"type":"tun","tag":"tun-in","mtu":9000}]"""
                    else """[{"type":"socks","tag":"socks-in","listen":"127.0.0.1","listen_port":1080}]"""
                val original = JsonParser.parseString("""{
                    "inbounds":$inbounds,
                    "outbounds":[$ingress${if (wg) "" else ",$middle"}],
                    "endpoints":${if (wg) "[$middle]" else "[]"},
                    "route":{"final":"exit","auto_detect_interface":true},
                    "experimental":{"clash_api":{"external_controller":"127.0.0.1:9090","secret":"test"}}
                }""").asJsonObject
                val draft = ChainTrafficMappingPolicy.Draft(10L, "exit", listOf(
                    ChainTrafficMappingPolicy.DialHop(2L, "exit", "Exit", transport, false, ChainTrafficLink("ingress")),
                    ChainTrafficMappingPolicy.DialHop(1L, "ingress", "Ingress", "VLESS", false)
                ), true, true)
                val chains = ChainTrafficMappingPolicy.finish(listOf(draft), original)
                val chain = chains.getValue(10L)
                val prepared = ChainStatisticsConfig.prepareRuntimeSession(original.toString(), chains, bundled = true)
                assertEquals("route:exit", prepared.plan.source(chain, 1).key)
                assertEquals(if (wg) "detour:exit" else null, prepared.plan.source(chain, 0).key)
                val actual = JsonParser.parseString(prepared.config).asJsonObject
                val api = actual.getAsJsonObject("experimental").getAsJsonObject("clash_api")
                assertEquals("exit", api.getAsJsonArray("nf_chain_routes")[0].asString)
                api.remove("nf_chain_routes")
                if (wg) assertEquals("detour:exit", actual.getAsJsonArray("endpoints")[0].asJsonObject.remove("nf_chain_counter").asString)
                // No changes to transport, multiplex, routing, TUN or local SOCKS.
                assertEquals("$transport / tun=$tun", original, actual)
                assertEquals(original.toString(), ChainStatisticsConfig.prepareRuntimeSession(
                    original.toString(), chains, bundled = false).config)
            }
        }
    }

    @Test fun ambiguousSharedWireGuardBoundaryIsNeverInstrumented() {
        val root = JsonParser.parseString("""{
          "outbounds":[{"type":"vless","tag":"ingress"}],
          "endpoints":[{"type":"wireguard","tag":"exit","detour":"ingress"}],
          "experimental":{"clash_api":{"external_controller":"127.0.0.1:9090","secret":"test"}}
        }""").asJsonObject
        val hops = listOf(
            ChainTrafficMappingPolicy.DialHop(2L, "exit", "AWG", "AWG", false, ChainTrafficLink("ingress")),
            ChainTrafficMappingPolicy.DialHop(1L, "ingress", "VLESS", "VLESS", false))
        val chains = ChainTrafficMappingPolicy.finish(listOf(
            ChainTrafficMappingPolicy.Draft(10L, "exit", hops, true, true),
            ChainTrafficMappingPolicy.Draft(11L, "exit", hops, true, true)), root)
        assertEquals(2, chains.size)
        val prepared = ChainStatisticsConfig.prepareRuntimeSession(root.toString(), chains, true)
        assertEquals(root.toString(), prepared.config)
        assertTrue(prepared.plan.wireGuardBoundaries.isEmpty())
        assertTrue(prepared.plan.routes.isEmpty())
    }
}
