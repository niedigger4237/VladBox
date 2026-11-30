package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.ChainTrafficMappingPolicy.DialHop
import io.nekohasekai.sagernet.fmt.ChainTrafficMappingPolicy.Draft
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
}
