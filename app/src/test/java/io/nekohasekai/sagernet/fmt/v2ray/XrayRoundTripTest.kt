package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.widget.ProfileQrPayload
import io.nekohasekai.sagernet.widget.QrRoundTripFixture
import kotlinx.coroutines.runBlocking
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Production export -> serialized JSON -> managed import -> re-export.
 * Compare JSON structurally, independent of object key order. Also compare
 * source fields explicitly: re-export equality alone cannot detect initial loss.
 */
class XrayRoundTripTest {
    private val id = "00000000-0000-4000-8000-000000000001"
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val realityKey = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })

    private fun <T : AbstractBean> ready(bean: T): T = bean.apply {
        serverAddress = "example.org"
        serverPort = 443
        name = "Round trip — fixture"
        initializeDefaultValues()
    }

    private fun tree(value: Any?): Any? = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { tree(value.get(it)) }
        is JSONArray -> (0 until value.length()).map { tree(value.get(it)) }
        JSONObject.NULL -> null
        else -> value
    }

    private fun roundTrip(bean: AbstractBean, format: XrayJsonExport.Format): AbstractBean {
        val exported = XrayJsonExport.export(bean, format).first
        val restored = XrayJsonImport.parse(JSONObject(exported)).single()
        val context = "${format.name}: ${bean.javaClass.simpleName}"
        assertEquals(context, bean.javaClass, restored.javaClass)
        assertEquals(context, bean.name, restored.name)
        assertEquals(context, bean.serverAddress, restored.serverAddress)
        assertEquals(context, bean.serverPort, restored.serverPort)
        assertEquals(context, tree(JSONObject(exported)), tree(XrayJsonExport.build(restored, format)))
        return restored
    }

    private fun values(value: String) = value.split(',', '\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }

    private fun assertStream(a: StandardV2RayBean, b: StandardV2RayBean) {
        assertEquals(a.type, b.type)
        assertEquals(a.security, b.security)
        assertEquals(a.sni, b.sni)
        assertEquals(a.realityPubKey, b.realityPubKey)
        assertEquals(a.realityShortId, b.realityShortId)
        assertEquals(a.realityMldsa65Verify, b.realityMldsa65Verify)
        assertEquals(a.effectiveRealityHybridMode(), b.effectiveRealityHybridMode())
        assertEquals(if (a.realityPubKey.isNotBlank()) a.utlsFingerprint.ifBlank { "chrome" } else a.utlsFingerprint, b.utlsFingerprint)
        assertEquals(values(a.alpn), values(b.alpn))
        assertEquals(a.tlsMinVersion, b.tlsMinVersion)
        assertEquals(a.tlsMaxVersion, b.tlsMaxVersion)
        assertEquals(values(a.tlsCipherSuites), values(b.tlsCipherSuites))
        assertEquals(values(a.tlsCurves), values(b.tlsCurves))
        assertEquals(a.allowInsecure, b.allowInsecure)
        if (a.type in setOf("ws", "httpupgrade", "xhttp")) {
            assertEquals(a.host, b.host)
            assertEquals(a.path.ifBlank { "/" }, b.path)
        }
        if (a.type in setOf("ws", "httpupgrade")) assertEquals(a.transportHeaders, b.transportHeaders)
        if (a.type == "grpc") {
            assertEquals(a.path, b.path)
            assertEquals(a.grpcIdleTimeout, b.grpcIdleTimeout)
            assertEquals(a.grpcPingTimeout, b.grpcPingTimeout)
            assertEquals(a.grpcPermitWithoutStream, b.grpcPermitWithoutStream)
        }
        if (a.type == "xhttp") {
            val reality = a.realityPubKey.isNotBlank()
            val original = XhttpExtra.toSingBox(a.xhttpExtra, a.xhttpMode, reality)
            val restored = XhttpExtra.toSingBox(b.xhttpExtra, b.xhttpMode, reality)
            assertEquals(original, restored)
            assertEquals(XhttpExtra.resolveMode(a.xhttpMode, reality, original.containsKey("download")),
                XhttpExtra.resolveMode(b.xhttpMode, reality, restored.containsKey("download")))
        }
    }

    @Test fun vlessAndVmessTransportMatrix() {
        for (format in XrayJsonExport.Format.entries) {
            for (vless in listOf(true, false)) {
                for (transport in listOf("tcp", "ws", "httpupgrade", "grpc", "xhttp")) {
                    val source = ready(VMessBean().apply {
                        uuid = id; alterId = if (vless) -1 else 0
                        encryption = if (vless) "" else "aes-128-gcm"
                        if (vless) vlessEncryption = "none"
                        type = transport; security = "tls"; sni = "tls.example.org"
                        utlsFingerprint = "firefox"; alpn = "h2\nhttp/1.1"
                        tlsMinVersion = "1.2"; tlsMaxVersion = "1.3"
                        tlsCipherSuites = "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256\nTLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384"
                        tlsCurves = "X25519,P256"
                        when (transport) {
                            "ws", "httpupgrade" -> { host = "cdn.example.org"; path = "/proxy"; transportHeaders = "X-Fixture: yes" }
                            "grpc" -> { path = "service"; grpcIdleTimeout = 30; grpcPingTimeout = 15; grpcPermitWithoutStream = true }
                            "xhttp" -> { host = "cdn.example.org"; path = "/x"; xhttpMode = "auto"; xhttpExtra = """{"x_padding_bytes":"120-240","xmux":{"max_concurrency":"4-8"}}""" }
                        }
                    })
                    val restored = roundTrip(source, format) as VMessBean
                    assertEquals(source.uuid, restored.uuid)
                    assertEquals(source.alterId, restored.alterId)
                    assertEquals(source.encryption, restored.encryption)
                    assertEquals(source.vlessEncryption, restored.vlessEncryption)
                    assertStream(source, restored)
                }
            }
        }
    }

    @Test fun realityVisionAndXhttpIncludingEmptyExtra() {
        for (format in XrayJsonExport.Format.entries) {
            for (transport in listOf("tcp", "grpc", "xhttp")) {
                val source = ready(VMessBean().apply {
                    uuid = id; alterId = -1; vlessEncryption = "none"; type = transport
                    security = "tls"; sni = "reality.example.org"; realityPubKey = realityKey
                    realityShortId = "a1b2"; utlsFingerprint = "firefox"
                    if (transport == "tcp") encryption = "xtls-rprx-vision"
                    if (transport == "grpc") path = "service"
                    if (transport == "xhttp") { path = "/x"; xhttpMode = "auto" }
                })
                val restored = roundTrip(source, format) as VMessBean
                assertEquals(source.uuid, restored.uuid)
                assertEquals(source.encryption, restored.encryption)
                assertStream(source, restored)
                if (transport == "xhttp") assertEquals("", restored.xhttpExtra)
            }
        }
    }

    @Test fun trojanAndSimpleProxies() {
        for (format in XrayJsonExport.Format.entries) {
            for (transport in listOf("tcp", "ws", "httpupgrade", "grpc", "xhttp")) {
                val source = ready(TrojanBean().apply {
                    password = "fixture:p@ss"; type = transport; security = "tls"; sni = "tls.example.org"
                    if (transport == "grpc") path = "service" else if (transport != "tcp") path = "/proxy"
                })
                val restored = roundTrip(source, format) as TrojanBean
                assertEquals(source.password, restored.password)
                assertStream(source, restored)
            }
            val http = ready(HttpBean().apply {
                username = "fixture"; password = "p@ss"; security = "tls"; sni = "tls.example.org"; alpn = "http/1.1"
            })
            val httpBack = roundTrip(http, format) as HttpBean
            assertEquals(http.username, httpBack.username); assertEquals(http.password, httpBack.password)
            assertStream(http, httpBack)
            val socks = ready(SOCKSBean().apply { username = "fixture"; password = "p@ss" })
            val socksBack = roundTrip(socks, format) as SOCKSBean
            assertEquals(socks.protocol, socksBack.protocol); assertEquals(socks.username, socksBack.username)
            assertEquals(socks.password, socksBack.password)
            val ss = ready(ShadowsocksBean().apply { method = "aes-256-gcm"; password = "p@ss" })
            val ssBack = roundTrip(ss, format) as ShadowsocksBean
            assertEquals(ss.method, ssBack.method); assertEquals(ss.password, ssBack.password)
        }
    }

    @Test fun wireguardNormalizesKeysAndPreservesPeerOptions() {
        for (format in XrayJsonExport.Format.entries) {
            val source = ready(WireGuardBean().apply {
                privateKey = key.trimEnd('='); peerPublicKey = key; peerPreSharedKey = key
                localAddress = "10.0.0.2/32,fd00::2/128"; wgAllowedIps = "0.0.0.0/0,::/0"
                mtu = 1380; persistentKeepalive = 17; reserved = "AQID"
            })
            val restored = roundTrip(source, format) as WireGuardBean
            assertEquals(key, restored.privateKey); assertEquals(key, restored.peerPublicKey)
            assertEquals(key, restored.peerPreSharedKey); assertEquals(source.localAddress, restored.localAddress)
            assertEquals(source.wgAllowedIps, restored.wgAllowedIps); assertEquals(source.mtu, restored.mtu)
            assertEquals(source.persistentKeepalive, restored.persistentKeepalive)
            assertEquals("1,2,3", restored.reserved)
            for (invalid in listOf("bad", "!!")) {
                val bad = ready(WireGuardBean().apply { privateKey = invalid; peerPublicKey = key; localAddress = "10.0.0.2/32" })
                assertTrue(runCatching { XrayJsonExport.build(bad, format) }.isFailure)
            }
        }
    }

    @Test fun modernHysteriaAndMldsa() {
        val format = XrayJsonExport.Format.MODERN
        val hy = ready(HysteriaBean().apply {
            protocolVersion = 2; serverPorts = "443"; authPayload = "fixture"; sni = "tls.example.org"; obfuscation = "mask"
        })
        val back = roundTrip(hy, format) as HysteriaBean
        assertEquals(hy.authPayload, back.authPayload); assertEquals(hy.serverPorts, back.serverPorts)
        assertEquals(hy.sni, back.sni); assertEquals(hy.obfuscation, back.obfuscation)
        assertEquals("salamander", back.hy2ObfsType); assertEquals("h3", back.alpn)
        assertTrue(runCatching { XrayJsonExport.build(hy, XrayJsonExport.Format.LEGACY) }.isFailure)
        val pq = ready(VMessBean().apply {
            uuid = id; alterId = -1; security = "tls"; realityPubKey = realityKey
            sni = "reality.example.org"; realityShortId = "a1b2"
            realityMldsa65Verify = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(1952) { (it % 251).toByte() })
        })
        assertStream(pq, roundTrip(pq, format) as VMessBean)
        assertTrue(runCatching { XrayJsonExport.build(pq, XrayJsonExport.Format.LEGACY) }.isFailure)
    }

    @Test fun xrayQrRoundTripForSupportedProtocolFamilies() = runBlocking {
        val profiles = listOf(
            ready(VMessBean().apply {
                uuid = id; alterId = -1; vlessEncryption = "none"; type = "xhttp"
                security = "tls"; sni = "tls.example.org"; realityPubKey = realityKey
                realityShortId = "abcd"; utlsFingerprint = "firefox"; path = "/x"; xhttpMode = "stream-one"
                xhttpExtra = """{"x_padding_bytes":"120-240"}"""
            }),
            ready(VMessBean().apply {
                uuid = id; alterId = 0; encryption = "aes-128-gcm"; type = "ws"
                security = "tls"; sni = "tls.example.org"; host = "cdn.example.org"; path = "/ws"
            }),
            ready(TrojanBean().apply { password = "p@ss"; type = "grpc"; path = "fixture"; security = "tls"; sni = "tls.example.org" }),
            ready(HttpBean().apply { username = "fixture"; password = "p@ss"; security = "tls"; sni = "tls.example.org" }),
            ready(SOCKSBean().apply { username = "fixture"; password = "p@ss" }),
            ready(ShadowsocksBean().apply { method = "aes-256-gcm"; password = "p@ss" }),
            ready(WireGuardBean().apply {
                privateKey = key; peerPublicKey = key; localAddress = "10.0.0.2/32"
                mtu = 1380; persistentKeepalive = 17; reserved = "1,2,3"
            }),
            ready(HysteriaBean().apply { protocolVersion = 2; serverPorts = "443"; authPayload = "fixture"; sni = "tls.example.org" })
        )
        for (source in profiles) for (format in XrayJsonExport.Format.values()) {
            if (source is HysteriaBean && format == XrayJsonExport.Format.LEGACY) continue
            val qrFormat = if (format == XrayJsonExport.Format.MODERN)
                ProfileQrPayload.Format.XRAY_MODERN else ProfileQrPayload.Format.XRAY_LEGACY
            val parsed = QrRoundTripFixture.roundTrip(ProxyEntity().putBean(source), qrFormat)
            assertTrue(parsed.managed)
            assertEquals(1, parsed.count)
            val back = parsed.beans.single()
            assertEquals(source.javaClass, back.javaClass)
            assertEquals(source.name, back.name)
            assertEquals(source.serverAddress, back.serverAddress)
            assertEquals(source.serverPort, back.serverPort)
            assertEquals(tree(XrayJsonExport.build(source, format)), tree(XrayJsonExport.build(back, format)))
            when (source) {
                is VMessBean -> {
                    back as VMessBean
                    assertEquals(source.uuid, back.uuid); assertEquals(source.alterId, back.alterId)
                    assertEquals(source.encryption, back.encryption); assertStream(source, back)
                }
                is TrojanBean -> { back as TrojanBean; assertEquals(source.password, back.password); assertStream(source, back) }
                is HttpBean -> { back as HttpBean; assertEquals(source.username, back.username); assertEquals(source.password, back.password) }
                is SOCKSBean -> { back as SOCKSBean; assertEquals(source.username, back.username); assertEquals(source.password, back.password) }
                is ShadowsocksBean -> { back as ShadowsocksBean; assertEquals(source.method, back.method); assertEquals(source.password, back.password) }
                is WireGuardBean -> {
                    back as WireGuardBean
                    assertEquals(source.privateKey, back.privateKey); assertEquals(source.peerPublicKey, back.peerPublicKey)
                    assertEquals(source.mtu, back.mtu); assertEquals(source.persistentKeepalive, back.persistentKeepalive)
                    assertEquals(source.reserved, back.reserved)
                }
                is HysteriaBean -> { back as HysteriaBean; assertEquals(source.authPayload, back.authPayload); assertEquals(source.serverPorts, back.serverPorts) }
            }
        }
    }

    @Test fun rejectsUnrepresentableSettings() {
        for (format in XrayJsonExport.Format.entries) {
            fun profile() = ready(VMessBean().apply { uuid = id; alterId = -1; security = "tls" })
            val sources = listOf(
                profile().apply { enableMux = true },
                profile().apply { enableECH = true },
                profile().apply { allowInsecure = true },
                profile().apply { outboundDialer = """{"tcp_fast_open":true}""" },
                profile().apply { customOutboundJson = "{}" },
                profile().apply { type = "ws"; wsMaxEarlyData = 2048 }
            )
            for (source in sources) assertTrue(runCatching { XrayJsonExport.build(source, format) }.isFailure)
        }
    }
}
