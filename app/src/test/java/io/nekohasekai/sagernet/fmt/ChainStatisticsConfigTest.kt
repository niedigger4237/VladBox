package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class ChainStatisticsConfigTest {
    private fun chain(id: Long = 10, exit: String = "proxy", inbound: String? = "c-0-mapping-0-2",
                      sharedExit: Boolean = false): ChainTrafficMapping =
        ChainTrafficMapping(id, exit, listOf(
            ChainTrafficHop(1, 1, "g-1", "First", "WG", false, true, null),
            ChainTrafficHop(2, 2, exit, "Second", "Plugin", inbound != null, sharedExit,
                ChainTrafficLink("g-1", inbound))
        ))

    private val config = """{"experimental":{"clash_api":{"external_controller":"127.0.0.1:9090","secret":"test"}},"outbounds":[]}"""

    @Test fun preparesRoutedAndMappingCountersWithoutEnablingDetourWrappers() {
        val chain = chain()
        val chains = mapOf(chain.profileId to chain)
        val plan = ChainStatisticsConfig.plan(chains)
        assertEquals(ChainStatisticsConfig.Source(ChainStatisticsConfig.Kind.EXTERNAL_MAPPING, "inbound:c-0-mapping-0-2"), plan.source(chain, 0))
        assertEquals(ChainStatisticsConfig.Source(ChainStatisticsConfig.Kind.ROUTED_PAYLOAD, "route:proxy"), plan.source(chain, 1))
        val result = ChainStatisticsConfig.prepare(config, chains, true)
        val api = JsonParser.parseString(result).asJsonObject.getAsJsonObject("experimental").getAsJsonObject("clash_api")
        assertEquals("proxy", api.getAsJsonArray("nf_chain_routes")[0].asString)
        assertEquals("g-1", api.getAsJsonObject("nf_chain_mappings").get("c-0-mapping-0-2").asString)
        assertFalse(result.contains("nf_chain_counter"))
        assertEquals(config, ChainStatisticsConfig.prepare(config, chains, false))
        assertEquals(config, ChainStatisticsConfig.prepare(config, emptyMap(), true))
    }

    @Test fun nativeDetourIsUnavailableAndSharedExitNotClaimed() {
        val chain = chain(inbound = null, sharedExit = true)
        val plan = ChainStatisticsConfig.plan(mapOf(10L to chain))
        assertEquals(ChainStatisticsConfig.Kind.UNAVAILABLE, plan.source(chain, 0).kind)
        assertEquals(ChainStatisticsConfig.Kind.UNAVAILABLE, plan.source(chain, 1).kind)
        assertTrue(plan.routes.isEmpty())
        assertTrue(plan.mappings.isEmpty())
    }

    @Test fun ambiguousMappingsAndEntryTagsAreNotUsed() {
        val a = chain()
        val b = chain(id = 11)
        val plan = ChainStatisticsConfig.plan(mapOf(10L to a, 11L to b))
        assertTrue(plan.routes.isEmpty())
        assertTrue(plan.mappings.isEmpty())
    }

    @Test fun onlyAuthenticatedLoopbackControllerIsModified() {
        val chains = mapOf(10L to chain())
        for (original in listOf(config.replace("test", ""), config.replace("127.0.0.1", "0.0.0.0"), "{}")) {
            assertEquals(original, ChainStatisticsConfig.prepare(original, chains, true))
        }
    }

    @Test fun capacityIsBoundedAndUtf8KeysAreValidated() {
        val chains = (1L..1100L).associateWith { chain(id = it, exit = "member-$it", inbound = "mapping-$it") }
        val plan = ChainStatisticsConfig.plan(chains)
        assertEquals(1024, plan.routes.size + plan.mappings.size)
        val long = chain(exit = "я".repeat(300), inbound = null)
        assertTrue(ChainStatisticsConfig.plan(mapOf(10L to long)).routes.isEmpty())
    }
}
