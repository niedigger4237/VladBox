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

    @Test fun productionRuntimeEnablesOnlyBundledVerifiedWireGuardBoundaries() {
        val chain = chain(inbound = null)
        val chains = mapOf(chain.profileId to chain)
        val root = JsonParser.parseString(config).asJsonObject
        root.add("endpoints", JsonParser.parseString("""[{"tag":"proxy","type":"wireguard","detour":"g-1"}]"""))
        val original = root.toString()
        val runtime = ChainStatisticsConfig.prepareRuntime(original, chains, bundled = true)
        assertEquals("detour:proxy", JsonParser.parseString(runtime).asJsonObject
            .getAsJsonArray("endpoints")[0].asJsonObject.get("nf_chain_counter").asString)
        assertEquals(original, ChainStatisticsConfig.prepareRuntime(original, chains, bundled = false))
        assertEquals(original, ChainStatisticsConfig.prepareRuntime(original, emptyMap(), bundled = true))
        for (unsupported in listOf("vless", "hysteria2", "tuic", "naive")) {
            val other = original.replace("\"wireguard\"", "\"$unsupported\"")
            assertFalse(ChainStatisticsConfig.prepareRuntime(other, chains, true).contains("nf_chain_counter"))
        }
        for (unsafe in listOf(original.replace("127.0.0.1", "0.0.0.0"), original.replace("\"test\"", "\"\""))) {
            assertEquals(unsafe, ChainStatisticsConfig.prepareRuntime(unsafe, chains, true))
        }
        val shared = chain(inbound = null, sharedExit = true)
        assertFalse(ChainStatisticsConfig.prepareRuntime(original, mapOf(shared.profileId to shared), true)
            .contains("nf_chain_counter"))
    }

    @Test fun preparedSessionReportsOnlyActuallyInjectedCounters() {
        val chain = chain(inbound = null)
        val chains = mapOf(chain.profileId to chain)
        val original = config.replace("\"outbounds\":[]",
            """"endpoints":[{"tag":"proxy","type":"wireguard","detour":"g-1"}]""")
        val prepared = ChainStatisticsConfig.prepareRuntimeSession(original, chains, true)
        assertEquals("detour:proxy", prepared.plan.source(chain, 0).key)
        assertEquals("route:proxy", prepared.plan.source(chain, 1).key)
        for (disabled in listOf(
            ChainStatisticsConfig.prepareRuntimeSession(original, chains, false),
            ChainStatisticsConfig.prepareRuntimeSession(original.replace("\"test\"", "\"\""), chains, true),
            ChainStatisticsConfig.prepareRuntimeSession("invalid", chains, true)
        )) {
            assertTrue(disabled.plan.routes.isEmpty())
            assertTrue(disabled.plan.wireGuardBoundaries.isEmpty())
        }
    }

    @Test fun onlyVerifiedWireGuardEndpointCanUseNativeBoundaryCounter() {
        val chain = chain(inbound = null)
        val chains = mapOf(10L to chain)
        val original = config.replace("\"outbounds\":[]", """
            "outbounds":[{"tag":"g-1","type":"vless"}],
            "endpoints":[{"tag":"proxy","type":"wireguard","detour":"g-1"}]
        """.trimIndent())
        val root = JsonParser.parseString(original).asJsonObject
        val base = ChainStatisticsConfig.plan(chains)
        assertTrue(ChainStatisticsConfig.wireGuardPlan(base, chains, root).wireGuardBoundaries.isEmpty())
        val plan = ChainStatisticsConfig.wireGuardPlan(base, chains, root, enabled = true)
        assertEquals(ChainStatisticsConfig.Source(ChainStatisticsConfig.Kind.WIREGUARD_DATAGRAM, "detour:proxy"), plan.source(chain, 0))
        assertFalse(ChainStatisticsConfig.prepare(original, chains, true).contains("nf_chain_counter"))
        val prepared = ChainStatisticsConfig.prepare(original, chains, true, enableWireGuardBoundaries = true)
        assertEquals("detour:proxy", JsonParser.parseString(prepared).asJsonObject
            .getAsJsonArray("endpoints")[0].asJsonObject.get("nf_chain_counter").asString)
        assertEquals(original, ChainStatisticsConfig.prepare(original, chains, false, true))
        for (unsupported in listOf("hysteria2", "tuic", "vless", "naive")) {
            val other = original.replace("\"wireguard\"", "\"$unsupported\"")
            assertFalse(ChainStatisticsConfig.prepare(other, chains, true, true).contains("nf_chain_counter"))
        }
        assertFalse(ChainStatisticsConfig.prepare(original.replace("\"detour\":\"g-1\"", "\"detour\":\"other\""),
            chains, true, true).contains("nf_chain_counter"))
        val shared = chain(inbound = null, sharedExit = true)
        assertTrue(ChainStatisticsConfig.wireGuardPlan(base, mapOf(10L to shared), root, true).wireGuardBoundaries.isEmpty())
    }

    @Test fun sharedExternalOutboundDoesNotLeakItsForwardingTraffic() {
        val shared = chain(sharedExit = true)
        val plan = ChainStatisticsConfig.plan(mapOf(shared.profileId to shared))
        assertTrue(plan.mappings.isEmpty())
        assertTrue(plan.routes.isEmpty())
        assertEquals(ChainStatisticsConfig.Kind.UNAVAILABLE, plan.source(shared, 0).kind)
        // A shared ingress is safe if the *downstream* plugin has a unique mapping.
        val exclusive = chain()
        val specific = ChainStatisticsConfig.plan(mapOf(exclusive.profileId to exclusive))
        assertTrue(exclusive.hops.first().sharedOutbound)
        assertEquals("inbound:c-0-mapping-0-2", specific.source(exclusive, 0).key)
    }
}
