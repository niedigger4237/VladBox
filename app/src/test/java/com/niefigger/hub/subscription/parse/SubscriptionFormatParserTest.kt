package com.niefigger.hub.subscription.parse

import com.niefigger.hub.group.RawUpdater
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.PortableChainBundle
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.importing.SubscriptionFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class SubscriptionFormatParserTest {
    private val vless = "vless://00000000-0000-4000-8000-000000000001@example.org:443?type=tcp&security=tls#Fixture"
    private val xray = """{"protocol":"vless","settings":{"address":"example.org","port":443,"id":"00000000-0000-4000-8000-000000000001"}}"""

    @Test fun bomAndPlainLinksKeepCompatibilityEntryPoints() = runBlocking {
        val input = " \uFEFF" + vless + "\r\nsocks5://user:pass@example.net:1080#SOCKS"
        val direct = requireNotNull(SubscriptionFormatParser.parseRaw(input))
        val public = requireNotNull(RawUpdater.parseRaw(input))
        assertEquals(listOf("Fixture", "SOCKS"), direct.map { it.name })
        assertEquals(direct.map { it.serverAddress }, public.map { it.serverAddress })
        assertEquals(direct.map { it.name }, public.map { it.name })
    }

    @Test fun xrayRecognitionAndFailureRetainCallbackBoundary() = runBlocking {
        var profiles = 0
        val result = RawUpdater.parseRaw(xray, "Fixture.json", onXrayProfiles = { profiles++ })
        assertTrue(requireNotNull(result).single() is VMessBean)
        assertEquals(1, profiles)
        assertTrue(runCatching {
            RawUpdater.parseRaw(xray + " trailing", onXrayProfiles = { profiles++ })
        }.isFailure)
        assertEquals(1, profiles)
        assertTrue(runCatching { RawUpdater.parseRaw("vless://example.org:443") }.isFailure)
    }

    @Test fun wireGuardAndAwgKeepIniFieldsAndFilename() = runBlocking {
        val privateKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
        val peerKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 33).toByte() })
        val conf = """
            [Interface]
            PrivateKey = $privateKey
            Address = 10.0.0.2/32
            S4 = 32
            [Peer]
            PublicKey = $peerKey
            Endpoint = example.org:51820
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()
        val bean = requireNotNull(RawUpdater.parseRaw(conf, "AWG fixture.conf")).single() as WireGuardBean
        assertEquals("AWG fixture", bean.name)
        assertTrue(bean.isAmnezia)
        assertEquals(32, bean.awgS4.toInt())
        assertEquals("example.org", bean.serverAddress)
        assertEquals(51820, bean.serverPort.toInt())
        assertEquals(bean.awgS4, RawUpdater.parseWireGuard(conf).single().awgS4)
    }

    @Test fun bundleAdmissionAndSubscriptionExceptionsRemainExplicit() = runBlocking {
        val failure = runCatching { RawUpdater.parseRaw("sn://bundle?invalid") }.exceptionOrNull()
        assertEquals("SN chain bundles require managed profile import", failure?.message)
        val mixed = runCatching { RawUpdater.parseRaw(vless + "\nsn://bundle?invalid") }.exceptionOrNull()
        assertEquals("Import SN chain bundles separately", mixed?.message)
        val subscription = runCatching {
            RawUpdater.parseRaw("clash://install-config?url=https%3A%2F%2Fexample.org%2Fsub")
        }.exceptionOrNull()
        assertTrue(subscription is SubscriptionFoundException)
    }

    @Test fun validBundlePublishesChainIdentityOnceWithoutXrayProfileCallback() = runBlocking {
        fun leaf(id: Long, host: String) = ProxyEntity(id = id).putBean(VMessBean().apply {
            alterId = -1
            uuid = "00000000-0000-4000-8000-000000000001"
            serverAddress = host
            serverPort = 443
            name = host
            initializeDefaultValues()
        })
        val a = leaf(1, "entry.example.org")
        val b = leaf(2, "exit.example.org")
        val chain = ProxyEntity(id = 3).putBean(ChainBean().apply {
            name = "Fixture chain"
            proxies = listOf(1L, 2L, 1L)
            initializeDefaultValues()
        })
        val all = listOf(a, b, chain).associateBy { it.id }
        val link = PortableChainBundle.export(listOf(chain)) { all[it] }
        var callbacks = 0
        var imported: List<XrayJsonImport.ImportedChain> = emptyList()
        val beans = requireNotNull(RawUpdater.parseRaw(" \uFEFF$link\n",
            onXrayChains = { callbacks++; imported = it },
            onXrayProfiles = { error("SN bundle must not report Xray profiles") }))
        assertEquals(1, callbacks)
        assertEquals(listOf("entry.example.org", "exit.example.org"), beans.map { it.serverAddress })
        val hops = imported.single().hops
        assertEquals(3, hops.size)
        assertSame(beans[0], hops[0])
        assertSame(beans[1], hops[1])
        assertSame(beans[0], hops[2])
    }
}
