package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.ssh.SSHBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.tuic.parseTuic
import io.nekohasekai.sagernet.fmt.tuic.tuicRelayOptions
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.XrayJsonImport
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.widget.ProfileQrPayload
import io.nekohasekai.sagernet.widget.QrRoundTripFixture
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSBean
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

/** Test the public sharing and clipboard import paths, not private URI builders. */
class ShareLinkRoundTripTest {
    private val uuid = "00000000-0000-4000-8000-000000000001"
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray(Charsets.UTF_8))

    private fun fixtures(): List<String> = listOf(
        "vless://$uuid@example.org:8443?security=tls&type=tcp&encryption=none&sni=tls.example.org&fp=firefox&flow=xtls-rprx-vision#VLESS",
        "vless://$uuid@example.org:8443?security=reality&type=xhttp&encryption=none&sni=tls.example.org&fp=firefox&pbk=${key.trimEnd('=')}&sid=abcd&mode=stream-one&path=%2Fproxy#Reality",
        "vmess://" + b64("""{"v":"2","ps":"VMess","add":"example.org","port":"8443","id":"$uuid","aid":"0","scy":"aes-128-gcm","net":"ws","host":"cdn.example.org","path":"/proxy","tls":"tls","sni":"tls.example.org","fp":"firefox","ed":1024,"eh":"Sec-WebSocket-Protocol"}"""),
        "trojan://p%40ss@example.org:8443?security=tls&type=grpc&serviceName=service&sni=tls.example.org#Trojan",
        "trojan://p%40ss@example.org:8443?security=none&type=tcp#TrojanPlain",
        "trojan-go://p%40ss@example.org:8443?type=ws&host=cdn.example.org&path=%2Fproxy&sni=tls.example.org#TrojanGo",
        "ss://${b64("aes-256-gcm:p@ss:fixture")}@example.org:8388#Shadowsocks",
        "socks4://user@example.org:1080#SOCKS4",
        "socks4a://user@example.org:1080#SOCKS4A",
        "socks5://user:p%40ss@example.org:1080#SOCKS5",
        "http://user:p%40ss@example.org:8080#HTTP",
        "https://user:p%40ss@example.org:8443?sni=tls.example.org&alpn=http%2F1.1#HTTPS",
        "hysteria://example.org:8443?auth=fixture&peer=tls.example.org&upmbps=10&downmbps=50&alpn=hysteria#Hysteria1",
        "hy2://user:p%40ss@example.org:8443?sni=tls.example.org&obfs=salamander&obfs-password=mask#Hysteria2",
        "tuic://$uuid:p%40ss@example.org:8443?sni=tls.example.org&congestion_control=bbr&udp_relay_mode=native&heartbeat=10s#TUIC",
        "naive+quic://user:p%40ss@example.org:8443?sni=tls.example.org&extra-headers=X-Test%3A%20a%2Bb%25#Naive",
        "mierus://user:p%40ss@example.org?profile=Mieru&port=8443&protocol=UDP&mtu=1300",
        "anytls://p%40ss@example.org:8443?sni=tls.example.org&fp=firefox&alpn=h2#AnyTLS"
    )

    private suspend fun importOne(link: String): AbstractBean =
        requireNotNull(RawUpdater.parseRaw(link)).single()

    private fun <T : AbstractBean> ready(bean: T): T = bean.apply {
        serverAddress = "example.org"; serverPort = 8443; name = javaClass.simpleName
        initializeDefaultValues()
    }

    private fun sameSerialized(source: AbstractBean, restored: AbstractBean) {
        assertEquals(source.name, source.javaClass, restored.javaClass)
        assertEquals(source.name, source.serverAddress, restored.serverAddress)
        assertEquals(source.name, source.name, restored.name)
        assertArrayEquals(source.name, KryoConverters.serialize(source), KryoConverters.serialize(restored))
    }

    @Test fun standardRoundTripAndReexportForSupportedProtocols() = runBlocking {
        for (fixture in fixtures()) {
            val source = importOne(fixture)
            val entity = ProxyEntity().putBean(source)
            assertTrue(source.name, entity.haveStandardLink())
            val link = entity.toStdLink()
            val restored = importOne(link)
            sameSerialized(source, restored)
            assertEquals(source.name, link, ProxyEntity().putBean(restored).toStdLink())
        }
    }

    private suspend fun snSources(): List<AbstractBean> = fixtures().map { importOne(it) } + listOf(
            ready(SSHBean().apply { username = "fixture"; authType = SSHBean.AUTH_TYPE_PRIVATE_KEY; privateKey = "fixture-key"; privateKeyPassphrase = "fixture-pass"; hostKeyAlgorithms = "ssh-ed25519" }),
            ready(WireGuardBean().apply { privateKey = key; peerPublicKey = key; localAddress = "10.0.0.2/32"; reserved = "1,2,3" }),
            ready(WireGuardBean().apply { privateKey = key; peerPublicKey = key; localAddress = "10.0.0.2/32"; awgJc = 4; awgJmin = 40; awgJmax = 70 }),
            ready(ShadowTLSBean().apply { password = "fixture"; version = 3; sni = "tls.example.org" }),
            ready(ConfigBean().apply { type = 1; config = """{"type":"direct"}""" })
        )

    @Test fun snRoundTripForEveryShareableProtocol() = runBlocking {
        for (source in snSources()) {
            val link = source.toUniversalLink()
            sameSerialized(source, importOne(link))
            val legacy = "sn://" + link.substringAfter("sn://").substringBefore('?') + ":" +
                Base64.getEncoder().encodeToString(KryoConverters.serialize(source))
            sameSerialized(source, importOne(legacy))
            assertEquals(source.name, link, importOne(link).toUniversalLink())
        }
    }

    @Test fun standardAndSnQrUseProductionExportAndScannerImport() = runBlocking {
        for (fixture in fixtures()) {
            val source = importOne(fixture)
            val entity = ProxyEntity().putBean(source)
            assertTrue(source.name, ProfileQrPayload.supports(entity, ProfileQrPayload.Format.STANDARD))
            val parsed = QrRoundTripFixture.roundTrip(entity, ProfileQrPayload.Format.STANDARD)
            assertEquals(1, parsed.count)
            assertTrue(parsed.chains.isEmpty())
            sameSerialized(source, parsed.beans.single())
        }
        val advanced = ready(VMessBean().apply {
            alterId = -1; uuid = this@ShareLinkRoundTripTest.uuid
            security = "tls"; type = "xhttp"; sni = "tls.example.org"; path = "/x"
            enableMux = true; muxConcurrency = 8
            enableECH = true; echConfig = "fixture-ech"
            tlsClientCertificate = "fixture-cert"; tlsClientKey = "fixture-key"
            xhttpExtra = """{"x_padding_bytes":"100-200"}"""
        })
        val awg31 = ready(WireGuardBean().apply {
            privateKey = key; peerPublicKey = key; localAddress = "10.0.0.2/32"
            mtu = 0; persistentKeepalive = 0
            awgJc = 4; awgJmin = 40; awgJmax = 70
            awgS1 = 12; awgS2 = 13; awgS3 = 14; awgS4 = 32
            awgH1 = "100-110"; awgH2 = "200-210"; awgH3 = "300-310"; awgH4 = "400-410"
            awgI1 = "<b 0x01>"; awgHpk = key; awgRekeyTimeout = "5"
        })
        for (source in snSources() + listOf(advanced, awg31)) {
            val parsed = QrRoundTripFixture.roundTrip(ProxyEntity().putBean(source), ProfileQrPayload.Format.SN)
            assertEquals(1, parsed.count)
            sameSerialized(source, parsed.beans.single())
            if (source is WireGuardBean) {
                val back = parsed.beans.single() as WireGuardBean
                for (field in WireGuardBean::class.java.fields.filter {
                    !java.lang.reflect.Modifier.isStatic(it.modifiers) && !java.lang.reflect.Modifier.isTransient(it.modifiers)
                }) assertEquals(field.name, field.get(source), field.get(back))
            }
        }
    }

    @Test fun tuicRelaySettingsSurviveStandardAndSnRoundTrip() = runBlocking {
        val base = "tuic://$uuid:p%40ss@example.org:8443?sni=tls.example.org"
        val cases = listOf(
            Triple("&udp_relay_mode=native", "native", false),
            Triple("&udp_relay_mode=quic", "quic", false),
            Triple("&udp_relay_mode=native&udp_over_stream=1", "native", true),
            Triple("&udp_over_stream=1", "native", true)
        )
        for ((query, mode, overStream) in cases) {
            val source = importOne(base + query + "#TUIC") as TuicBean
            assertEquals(mode, source.udpRelayMode)
            assertEquals(overStream, source.tuicUdpOverStream)
            val entity = ProxyEntity().putBean(source)
            assertTrue(entity.haveStandardLink())
            val expected = if (overStream) mapOf("udp_over_stream" to true)
                else mapOf("udp_relay_mode" to mode)
            for (link in listOf(entity.toStdLink(), source.toUniversalLink())) {
                val restored = importOne(link) as TuicBean
                sameSerialized(source, restored)
                assertEquals(expected, tuicRelayOptions(restored.udpRelayMode, restored.tuicUdpOverStream))
            }
        }
        assertTrue(runCatching {
            parseTuic(base + "&udp_relay_mode=quic&udp_over_stream=1")
        }.isFailure)
    }

    @Test fun advancedOptionsUseSnInCompactExport() = runBlocking {
        val sources = listOf(
            ready(VMessBean().apply {
                uuid = this@ShareLinkRoundTripTest.uuid; alterId = -1; security = "tls"
                enableMux = true; muxConcurrency = 8; enableECH = true; echConfig = "fixture"
                tlsClientCertificate = "fixture-cert"; tlsClientKey = "fixture-key"
                outboundDialer = """{"tcp_fast_open":true}"""
            }),
            ready(HttpBean().apply { security = "tls"; utlsFingerprint = "firefox" }),
            ready(SOCKSBean().apply { sUoT = true }),
            ready(ShadowsocksBean().apply { enableMux = true; password = "fixture" }),
            ready(HysteriaBean().apply { authPayload = "fixture"; hy2BbrProfile = "aggressive" }),
            ready(TuicBean().apply { uuid = this@ShareLinkRoundTripTest.uuid; token = "fixture"; tuicIdleTimeout = "30s" }),
            ready(NaiveBean().apply { memoryProfile = "automatic"; sUoT = true }),
            ready(AnyTLSBean().apply { password = "fixture"; minIdleSession = "3" })
        )
        for (source in sources) {
            val entity = ProxyEntity().putBean(source)
            assertFalse(source.name, entity.haveStandardLink())
            assertTrue(source.name, runCatching { entity.toStdLink() }.isFailure)
            val link = entity.toStdLink(compact = true)
            assertTrue(source.name, link.startsWith("sn://"))
            sameSerialized(source, importOne(link))
        }
    }

    @Test fun mixedGroupWithoutChainsUsesNormalClipboardImport() = runBlocking {
        val first = importOne(fixtures().first())
        val second = ready(SOCKSBean().apply { outboundDialer = """{"tcp_fast_open":true}""" })
        val profiles = listOf(first, second).mapIndexed { i, bean -> ProxyEntity(id = i + 1L).putBean(bean) }
        val text = PortableChainBundle.exportGroup(profiles) { null }
        assertTrue(text.startsWith("vless://"))
        assertTrue(text.contains("\nsn://socks?"))
        val back = requireNotNull(RawUpdater.parseRaw(text))
        assertEquals(2, back.size)
        sameSerialized(first, back[0]); sameSerialized(second, back[1])
    }

    @Test fun bundleUsesManagedImportCallbackAndPreservesReferences() = runBlocking {
        val first = ProxyEntity(id = 10).putBean(importOne(fixtures().first()))
        val second = ProxyEntity(id = 20).putBean(importOne(fixtures().last()))
        val chain = ProxyEntity(id = 30).putBean(ready(ChainBean().apply { proxies = listOf(20L, 10L) }))
        val members = listOf(first, second, chain).associateBy { it.id }
        val link = PortableChainBundle.exportGroup(listOf(first, second, chain)) { members[it] }
        val chains = mutableListOf<XrayJsonImport.ImportedChain>()
        val imported = requireNotNull(RawUpdater.parseRaw(link, onXrayChains = { chains.addAll(it) }))
        assertEquals(2, imported.size)
        assertEquals(1, chains.size)
        assertSame(imported[1], chains.single().hops[0])
        assertSame(imported[0], chains.single().hops[1])
        assertTrue(runCatching { RawUpdater.parseRaw(link) }.isFailure)
    }
}
