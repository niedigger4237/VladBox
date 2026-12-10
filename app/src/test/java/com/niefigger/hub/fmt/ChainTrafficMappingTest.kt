package com.niefigger.hub.fmt

import com.google.gson.JsonParser
import com.niefigger.hub.fmt.ChainTrafficMappingPolicy.DialHop
import com.niefigger.hub.fmt.ChainTrafficMappingPolicy.Draft
import org.junit.Assert.*
import org.junit.Test

class ChainTrafficMappingTest {
    private fun hop(id: Long, tag: String, ingress: String? = null, mapping: String? = null,
                    external: Boolean = false) =
        DialHop(id, tag, "Profile $id", "Test", external,
            ingress?.let { ChainTrafficLink(it, mapping) })

    private fun draft(id: Long, vararg hops: DialHop, chain: Boolean = true, eligible: Boolean = true) =
        Draft(id, hops.first().tag, hops.toList(), chain, eligible)

    private fun config(json: String) = JsonParser.parseString(json).asJsonObject

    @Test fun keepsPhysicalOrderAndRepeatedProfileOccurrences() {
        val a = draft(100,
            hop(7, "proxy", "c-0-1-9"),
            hop(9, "c-0-1-9", "g-7"),
            hop(7, "g-7"))
        val mapping = ChainTrafficMappingPolicy.finish(listOf(a), config("""
            {"outbounds":[{"tag":"proxy","detour":"c-0-1-9"},{"tag":"c-0-1-9","detour":"g-7"}],
             "endpoints":[{"tag":"g-7","type":"wireguard"}]}
        """)).getValue(100)
        assertEquals("proxy", mapping.entryTag)
        assertEquals(listOf(7L, 9L, 7L), mapping.hops.map { it.profileId })
        assertEquals(listOf(1, 2, 3), mapping.hops.map { it.position })
        assertEquals(listOf("g-7", "c-0-1-9", "proxy"), mapping.hops.map { it.outboundTag })
        assertNull(mapping.hops.first().linkToIngress)
        assertEquals("g-7", mapping.hops[1].linkToIngress?.ingressTag)
        assertTrue(mapping.hops.none { it.sharedOutbound })
    }

    @Test fun sharedIngressIncludesOrdinaryAndIneligiblePaths() {
        val shared = hop(8, "actual-ingress")
        val a = draft(101, hop(10, "Member A", shared.tag), shared)
        val b = draft(102, hop(11, "Member B", shared.tag), shared, eligible = false)
        val c = draft(8, shared, chain = false)
        val result = ChainTrafficMappingPolicy.finish(listOf(a, b, c), config("""
            {"outbounds":[{"tag":"proxy","type":"selector","outbounds":["Member A","Member B"]},
              {"tag":"Member A","detour":"actual-ingress"},
              {"tag":"Member B","detour":"actual-ingress"},{"tag":"actual-ingress"}]}
        """))
        assertEquals(setOf(101L), result.keys)
        assertTrue(result.getValue(101).hops.first().sharedOutbound)
        assertFalse(result.getValue(101).hops.last().sharedOutbound)
    }

    @Test fun externalLinkRequiresTheActualMappingInboundAndRoute() {
        val path = draft(100, hop(9, "proxy", "g-8", "mapping", external = true), hop(8, "g-8"))
        val json = config("""
            {"outbounds":[{"tag":"proxy","type":"socks"},{"tag":"g-8"}],
             "inbounds":[{"tag":"mapping","type":"direct"}],
             "route":{"rules":[{"inbound":["mapping"],"outbound":"g-8"}]}}
        """)
        val result = ChainTrafficMappingPolicy.finish(listOf(path), json).getValue(100)
        assertTrue(result.hops.last().external)
        assertEquals("mapping", result.hops.last().linkToIngress?.mappingInboundTag)
        assertTrue(result.hops.last().linkToIngress?.externalMapping == true)
        json.remove("route")
        assertTrue(ChainTrafficMappingPolicy.finish(listOf(path), json).isEmpty())
    }

    @Test fun missingDuplicateAndRewiredTagsAreNotAdvertised() {
        val path = draft(100, hop(9, "proxy", "g-8"), hop(8, "g-8"))
        for (json in listOf(
            """{"outbounds":[{"tag":"proxy","detour":"g-8"}]}""",
            """{"outbounds":[{"tag":"proxy","detour":"g-8"},{"tag":"g-8"},{"tag":"g-8"}]}""",
            """{"outbounds":[{"tag":"proxy","detour":"other"},{"tag":"g-8"}]}"""
        )) assertTrue(ChainTrafficMappingPolicy.finish(listOf(path), config(json)).isEmpty())
    }

    @Test fun explicitSingleHopChainIsStillMappedButOrdinaryProfileIsNot() {
        val json = config("""{"outbounds":[{"tag":"proxy"},{"tag":"ordinary"}]}""")
        val mapped = ChainTrafficMappingPolicy.finish(listOf(draft(100, hop(9, "proxy")),
            draft(101, hop(10, "ordinary"), chain = false)), json)
        assertEquals(setOf(100L), mapped.keys)
        assertEquals(1, mapped.getValue(100).hops.size)
    }

    @Test fun recordingUsesEffectiveTagsAndOnlyReadsExternalMappingWhenNeeded() {
        val hops = mutableListOf<DialHop>()
        var mappingReads = 0
        val mapping = { mappingReads++; "mapping-9" }
        ChainTrafficMappingPolicy.recordHop(hops, 0, "exit", mapping) {
            hop(9, "exit", external = true)
        }
        assertEquals(0, mappingReads)
        ChainTrafficMappingPolicy.recordHop(hops, 1, "middle", mapping) {
            assertEquals(ChainTrafficLink("middle", "mapping-9"), hops.last().linkToIngress)
            hop(8, "middle")
        }
        ChainTrafficMappingPolicy.recordHop(hops, 2, "actual-shared", mapping) {
            assertEquals(ChainTrafficLink("actual-shared"), hops.last().linkToIngress)
            hop(7, "actual-shared")
        }
        assertEquals(1, mappingReads)
        assertEquals(listOf("exit", "middle", "actual-shared"), hops.map { it.tag })
        assertNull(hops.last().linkToIngress)
        val json = config("""
            {"outbounds":[{"tag":"exit","type":"socks"},{"tag":"middle","detour":"actual-shared"}],
             "endpoints":[{"tag":"actual-shared","type":"wireguard"}],
             "inbounds":[{"tag":"mapping-9","type":"direct"}],
             "route":{"rules":[{"inbound":["mapping-9"],"outbound":"middle"}]}}
        """)
        val result = ChainTrafficMappingPolicy.finish(
            listOf(Draft(100, "exit", hops.toList(), true, true),
                draft(7, hop(7, "actual-shared"), chain = false)), json).getValue(100)
        assertEquals(listOf("actual-shared", "middle", "exit"), result.hops.map { it.outboundTag })
        assertTrue(result.hops.first().sharedOutbound)
        assertEquals("mapping-9", result.hops.last().linkToIngress?.mappingInboundTag)
    }

    @Test fun independentDraftsKeepRepeatedProfilePositions() {
        val first = mutableListOf<DialHop>()
        val second = mutableListOf<DialHop>()
        for (hops in listOf(first, second)) {
            ChainTrafficMappingPolicy.recordHop(hops, 0, "exit", { error("No external mapping") }) {
                hop(7, "exit")
            }
            ChainTrafficMappingPolicy.recordHop(hops, 1, "ingress", { error("No external mapping") }) {
                hop(7, "ingress")
            }
        }
        assertEquals(first, second)
        assertEquals(listOf(7L, 7L), first.map { it.profileId })
        first.clear()
        assertEquals(2, second.size)
        assertEquals(ChainTrafficLink("ingress"), second.first().linkToIngress)
    }
}
