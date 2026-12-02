package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class PortableChainBundleTest {
    private fun leaf(id: Long, host: String) = ProxyEntity(id = id).putBean(VMessBean().apply {
        alterId = -1; uuid = "00000000-0000-4000-8000-000000000001"
        serverAddress = host; serverPort = 443; name = host
        enableMux = true; initializeDefaultValues()
    })

    private fun chain(id: Long, vararg hops: Long) = ProxyEntity(id = id).putBean(ChainBean().apply {
        name = "Chain fixture"; proxies = hops.toList(); initializeDefaultValues()
    })

    @Test fun nestedChainsPreserveOrderAndSharedIdentity() {
        val a = leaf(101, "entry.example.org")
        val b = leaf(202, "exit.example.org")
        val inner = chain(303, 101, 202)
        val outer = chain(404, 303, 101)
        val all = listOf(a, b, inner, outer).associateBy { it.id }
        val link = PortableChainBundle.export(listOf(outer, a)) { all[it] }
        val back = PortableChainBundle.parse(link)
        assertEquals(listOf("entry.example.org", "exit.example.org"), back.beans.map { it.serverAddress })
        assertEquals(2, back.chains.size)
        assertSame(back.beans[0], back.chains[0].hops[0])
        assertSame(back.beans[1], back.chains[0].hops[1])
        assertSame(back.chains[0].source, back.chains[1].hops[0])
        assertSame(back.beans[0], back.chains[1].hops[1])
        assertTrue((back.beans[0] as VMessBean).enableMux)
    }

    @Test fun rejectsMissingAndCircularDependencies() {
        val a = leaf(1, "entry.example.org")
        for (bad in listOf(chain(2, 1, 99), chain(2, 1, 2))) {
            assertTrue(runCatching { PortableChainBundle.export(listOf(bad)) { if (it == 1L) a else bad.takeIf { b -> b.id == it } } }.isFailure)
        }
        assertTrue(runCatching { chain(2, 1, 1).toStdLink(compact = true) }.isFailure)
    }

    private fun bundle(nodes: JSONArray, version: Any = 1, suffix: String = "") =
        PortableChainBundle.PREFIX + SnPayload.encode(
            (JSONObject().put("version", version).put("nodes", nodes).toString() + suffix).toByteArray(Charsets.UTF_8))

    private fun member(entity: ProxyEntity) = JSONObject().put("link", entity.requireBean().toUniversalLink())

    @Test fun identicalProfilesRemainDistinctAndSharedReferencesStayShared() {
        val a = leaf(1, "same.example.org")
        val b = leaf(2, "same.example.org")
        val c = chain(3, 1, 2, 1)
        val all = listOf(a, b, c).associateBy { it.id }
        val restored = PortableChainBundle.parse(PortableChainBundle.export(listOf(c)) { all[it] })
        assertEquals(2, restored.beans.size)
        assertNotSame(restored.beans[0], restored.beans[1])
        assertSame(restored.chains.single().hops[0], restored.chains.single().hops[2])
        assertNotSame(restored.chains.single().hops[0], restored.chains.single().hops[1])
    }

    @Test fun rejectsKnownIncompatibleNestedChainBeforeExportOrImport() {
        val http = ProxyEntity(id = 10).putBean(io.nekohasekai.sagernet.fmt.http.HttpBean().apply {
            initializeDefaultValues(); serverAddress = "http.example.org"; serverPort = 8080
        })
        val wg = ProxyEntity(id = 11).putBean(io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean().apply {
            initializeDefaultValues(); serverAddress = "wg.example.org"; serverPort = 51820
        })
        val exit = leaf(12, "exit.example.org")
        val nested = chain(13, 11, 12)
        val invalid = chain(14, 10, 13)
        val all = listOf(http, wg, exit, nested, invalid).associateBy { it.id }
        assertTrue(runCatching { PortableChainBundle.export(listOf(invalid)) { all[it] } }.isFailure)
        val nodes = JSONArray().put(member(http)).put(member(wg)).put(member(exit))
            .put(JSONObject().put("name", "Nested").put("hops", JSONArray(listOf(1, 2))))
            .put(JSONObject().put("name", "Invalid").put("hops", JSONArray(listOf(0, 3))))
        assertTrue(runCatching { PortableChainBundle.parse(bundle(nodes)) }.isFailure)
        val valid = chain(15, 11, 10)
        val restored = PortableChainBundle.parse(PortableChainBundle.export(listOf(valid)) { all[it] })
        assertEquals(listOf("wg.example.org", "http.example.org"), restored.chains.single().hops.map { it.serverAddress })
    }

    @Test fun rejectsCoercedVersionNameAndTrailingData() {
        val nodes = JSONArray().put(member(leaf(1, "a.example.org"))).put(member(leaf(2, "b.example.org")))
            .put(JSONObject().put("name", "Chain").put("hops", JSONArray(listOf(0, 1))))
        for (bad in listOf("1", 1.5, 2)) {
            assertTrue(runCatching { PortableChainBundle.parse(bundle(nodes, bad)) }.isFailure)
        }
        assertTrue(runCatching { PortableChainBundle.parse(bundle(nodes, suffix = "{}")) }.isFailure)
        nodes.getJSONObject(2).put("name", 42)
        assertTrue(runCatching { PortableChainBundle.parse(bundle(nodes)) }.isFailure)
    }

    @Test fun rejectsForwardReferencesAndUnknownVersion() {
        val node = JSONObject().put("name", "Bad").put("hops", JSONArray(listOf(0, 1)))
        for (version in listOf(1, 2)) {
            val json = JSONObject().put("version", version).put("nodes", JSONArray().put(node))
            assertTrue(runCatching { PortableChainBundle.parse(PortableChainBundle.PREFIX + SnPayload.encode(json.toString().toByteArray())) }.isFailure)
        }
    }
}
