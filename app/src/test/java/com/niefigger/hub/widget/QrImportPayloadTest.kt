package com.niefigger.hub.widget

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.PortableChainBundle
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.v2ray.XrayJsonExport
import com.niefigger.hub.fmt.importing.SubscriptionFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QrImportPayloadTest {
    private fun leaf(id: Long, host: String) = ProxyEntity(id = id).putBean(VMessBean().apply {
        alterId = -1; uuid = "00000000-0000-4000-8000-000000000001"
        serverAddress = host; serverPort = 443; name = host
        security = "tls"; initializeDefaultValues()
    })

    @Test fun cameraAndGalleryParserAcceptsPortableChain() = runBlocking {
        val a = leaf(1, "entry.example.org")
        val b = leaf(2, "exit.example.org")
        val chain = ProxyEntity(id = 3).putBean(ChainBean().apply {
            name = "Chain fixture"; proxies = listOf(1L, 2L); initializeDefaultValues()
        })
        val entities = listOf(a, b, chain).associateBy { it.id }
        val link = PortableChainBundle.export(listOf(chain)) { entities[it] }
        val parsed = QrImportPayload.parse(link)
        assertTrue(parsed.managed)
        assertEquals(3, parsed.count)
        assertEquals("Chain fixture", parsed.chains.single().name)
        assertSame(parsed.beans[0], parsed.chains.single().hops[0])
        assertSame(parsed.beans[1], parsed.chains.single().hops[1])
    }

    @Test fun nestedChainQrPreservesOrderAndSharedDependencies() = runBlocking {
        val a = leaf(1, "entry.example.org")
        val b = leaf(2, "exit.example.org")
        val inner = ProxyEntity(id = 3).putBean(ChainBean().apply {
            name = "Inner"; proxies = listOf(1L, 2L); initializeDefaultValues()
        })
        val outer = ProxyEntity(id = 4).putBean(ChainBean().apply {
            name = "Outer"; proxies = listOf(3L, 1L); initializeDefaultValues()
        })
        val all = listOf(a, b, inner, outer).associateBy { it.id }
        val parsed = QrRoundTripFixture.roundTrip(outer, ProfileQrPayload.Format.SN) { all[it] }
        assertTrue(parsed.managed)
        assertEquals(4, parsed.count)
        assertEquals(listOf("Inner", "Outer"), parsed.chains.map { it.name })
        assertSame(parsed.beans[0], parsed.chains[0].hops[0])
        assertSame(parsed.beans[1], parsed.chains[0].hops[1])
        assertSame(parsed.chains[0].source, parsed.chains[1].hops[0])
        assertSame(parsed.beans[0], parsed.chains[1].hops[1])
        assertArrayEquals(com.niefigger.hub.fmt.KryoConverters.serialize(a.requireBean()),
            com.niefigger.hub.fmt.KryoConverters.serialize(parsed.beans[0]))
        assertArrayEquals(com.niefigger.hub.fmt.KryoConverters.serialize(b.requireBean()),
            com.niefigger.hub.fmt.KryoConverters.serialize(parsed.beans[1]))
    }

    @Test fun bothXrayFormatsUseManagedImport() = runBlocking {
        val bean = leaf(1, "example.org").requireBean()
        for (format in XrayJsonExport.Format.values()) {
            val parsed = QrImportPayload.parse(XrayJsonExport.build(bean, format).toString())
            assertTrue(parsed.managed)
            assertEquals(1, parsed.count)
            assertEquals("example.org", parsed.beans.single().serverAddress)
        }
    }

    @Test fun invalidPayloadFailsAndSubscriptionIsForwarded() = runBlocking {
        assertTrue(runCatching { QrImportPayload.parse("sn://vmess?!!!!") }.isFailure)
        assertTrue(runCatching { QrImportPayload.parse("unrelated text") }.isFailure)
        assertTrue(runCatching {
            QrImportPayload.parse("clash://install-config?url=https%3A%2F%2Fexample.org%2Fsub")
        }.exceptionOrNull() is SubscriptionFoundException)
        val parsed = QrImportPayload.parse("socks5://user:pass@example.org:1080#SOCKS")
        assertFalse(parsed.managed)
        assertEquals(1, parsed.count)
    }
}
