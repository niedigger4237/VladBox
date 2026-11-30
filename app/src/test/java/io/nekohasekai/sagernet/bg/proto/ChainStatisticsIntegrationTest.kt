package io.nekohasekai.sagernet.bg.proto

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.ChainStatisticsConfig
import io.nekohasekai.sagernet.fmt.ChainTrafficLink
import io.nekohasekai.sagernet.fmt.ChainTrafficMappingPolicy
import io.nekohasekai.sagernet.fmt.ChainTrafficMappingPolicy.DialHop
import io.nekohasekai.sagernet.fmt.ChainTrafficMappingPolicy.Draft
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Android-side pipeline integration with synthetic core responses.
 * Real transport, Binder and device lifecycle tests remain separate. */
class ChainStatisticsIntegrationTest {
    private val original = """
        {"outbounds":[{"tag":"first","type":"vless"},{"tag":"exit","type":"socks"}],
         "endpoints":[{"tag":"middle","type":"wireguard","detour":"first"}],
         "inbounds":[{"tag":"c-0-mapping-0-3","type":"direct"}],
         "route":{"rules":[{"inbound":["c-0-mapping-0-3"],"outbound":"middle"}]},
         "experimental":{"clash_api":{"external_controller":"127.0.0.1:9090","secret":"test"}}}
    """.trimIndent()
    private val draft = Draft(10, "exit", listOf(
        DialHop(3, "exit", "External exit", "Plugin", true, ChainTrafficLink("middle", "c-0-mapping-0-3")),
        DialHop(2, "middle", "Tunnel", "AWG", false, ChainTrafficLink("first")),
        DialHop(1, "first", "Ingress", "VLESS", false)
    ), isChain = true, eligible = true)

    @Test fun generatedTopologyThroughRuntimePlanToPerHopRates() = runBlocking {
        val chains = ChainTrafficMappingPolicy.finish(listOf(draft), JsonParser.parseString(original).asJsonObject)
        val chain = chains.getValue(10L)
        val prepared = ChainStatisticsConfig.prepareRuntimeSession(original, chains, bundled = true)
        val root = JsonParser.parseString(prepared.config).asJsonObject
        val api = root.getAsJsonObject("experimental").getAsJsonObject("clash_api")
        assertEquals("exit", api.getAsJsonArray("nf_chain_routes")[0].asString)
        assertEquals("middle", api.getAsJsonObject("nf_chain_mappings").get("c-0-mapping-0-3").asString)
        assertEquals("detour:middle", root.getAsJsonArray("endpoints")[0].asJsonObject.get("nf_chain_counter").asString)
        val plan = ChainStatisticsPlanCache().resolve {
            ChainStatisticsSnapshotPolicy.encodePlan(chain, prepared.plan)
        }!!
        assertEquals(listOf("Ingress", "Tunnel", "External exit"), plan.labels.map { it.name })
        assertEquals(listOf("detour:middle", "inbound:c-0-mapping-0-3", "route:exit"), plan.sources.map { it.key })
        val rates = ChainStatisticsRates(11, 10)
        fun sample(at: Long, json: String, session: Long = 11) = ChainStatisticsSnapshot(
            session, 10, at, plan.sources,
            ChainStatisticsSnapshotPolicy.decodeCounters(json, plan.keys)!!, plan.labels)
        val first = sample(1000, """{"version":1,"counters":{"detour:middle":{"rx":1000,"tx":500},"inbound:c-0-mapping-0-3":{"rx":900,"tx":400},"route:exit":{"rx":800,"tx":300}}}""")
        assertTrue(rates.update(first)!!.hops.all { it.bytesPerSecond == null })
        val second = sample(2000, """{"version":1,"counters":{"detour:middle":{"rx":2100,"tx":750},"inbound:c-0-mapping-0-3":{"rx":1900,"tx":600},"route:exit":{"rx":1700,"tx":450},"route:unrelated":{"rx":999999,"tx":999999}}}""")
        assertEquals(3, second.counters.size)
        assertNull(rates.update(second.copy(sessionId = 12)))
        assertEquals(listOf(1100L, 1000L, 900L), rates.update(second)!!.hops.map { it.bytesPerSecond?.rx })
        val missing = sample(3000, """{"version":1,"counters":{"route:exit":{"rx":1800,"tx":500}}}""")
        val result = rates.update(missing)!!.hops
        assertNull(result[0].total)
        assertNull(result[1].bytesPerSecond)
        assertEquals(100L, result[2].bytesPerSecond?.rx)
    }

    @Test fun externalCoreAndUnverifiedTopologyFailClosed() = runBlocking {
        val chains = ChainTrafficMappingPolicy.finish(listOf(draft), JsonParser.parseString(original).asJsonObject)
        val external = ChainStatisticsConfig.prepareRuntimeSession(original, chains, bundled = false)
        assertEquals(original, external.config)
        val plan = ChainStatisticsPlanCache().resolve {
            ChainStatisticsSnapshotPolicy.encodePlan(chains.getValue(10L), external.plan)
        }!!
        assertTrue(plan.keys.isEmpty())
        assertTrue(plan.sources.all { it.kind == ChainStatisticsConfig.Kind.UNAVAILABLE })
        val rewired = original.replace("\"detour\":\"first\"", "\"detour\":\"other\"")
        assertTrue(ChainTrafficMappingPolicy.finish(listOf(draft), JsonParser.parseString(rewired).asJsonObject).isEmpty())
    }
}
