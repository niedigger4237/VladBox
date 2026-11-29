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

    @Test fun rejectsForwardReferencesAndUnknownVersion() {
        val node = JSONObject().put("name", "Bad").put("hops", JSONArray(listOf(0, 1)))
        for (version in listOf(1, 2)) {
            val json = JSONObject().put("version", version).put("nodes", JSONArray().put(node))
            assertTrue(runCatching { PortableChainBundle.parse(PortableChainBundle.PREFIX + SnPayload.encode(json.toString().toByteArray())) }.isFailure)
        }
    }
}
