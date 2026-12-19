package com.niefigger.hub.subscription.parse

import com.niefigger.hub.group.RawUpdater
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.anytls.AnyTLSBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.tuic.TuicBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.yaml.snakeyaml.error.YAMLException

class SubscriptionClashParserTest {
    @Test fun mixedYamlKeepsOrderAndSkipsUnknownTypes() = runBlocking {
        val yaml = """
            proxies:
              - {name: Socks, type: socks5, server: example.org, port: 1080, username: user, password: fixture}
              - {name: Ignore, type: unsupported}
              - {name: SS, type: ss, server: example.net, port: 8388, cipher: dummy, password: fixture}
              - {name: AnyTLS, type: anytls, server: example.com, port: 443, password: fixture, sni: tls.example.com}
        """.trimIndent()
        val result = requireNotNull(RawUpdater.parseRaw(yaml))
        assertEquals(listOf("Socks", "SS", "AnyTLS"), result.map { it.name })
        assertEquals("user", (result[0] as SOCKSBean).username)
        assertEquals("none", (result[1] as ShadowsocksBean).method)
        assertEquals("none", RawUpdater.clashCipher("dummy"))
        assertEquals("aes-128-gcm", RawUpdater.clashCipher("aes-128-gcm"))
        assertEquals("tls.example.com", (result[2] as AnyTLSBean).sni)
    }

    @Test fun vlessRealityKeepsGlobalFingerprintAndWebsocketSniFallback() {
        val yaml = """
            global-client-fingerprint: firefox
            proxies:
              - name: Reality
                type: vless
                server: example.org
                port: 443
                uuid: 00000000-0000-4000-8000-000000000001
                reality-opts:
                  public-key: test-key
                  short-id: abcd
              - name: WS
                type: vless
                server: example.net
                port: 443
                uuid: 00000000-0000-4000-8000-000000000001
                tls: true
                network: ws
                ws-opts:
                  path: /fixture
                  headers:
                    Host: cdn.example.net
        """.trimIndent()
        val list = mutableListOf<AbstractBean>()
        val result = SubscriptionClashParser.parse(yaml, list)
        assertSame(list, result)
        val reality = result[0] as VMessBean
        assertTrue(reality.isVLESS)
        assertEquals("test-key", reality.realityPubKey)
        assertEquals("abcd", reality.realityShortId)
        assertEquals("firefox", reality.utlsFingerprint)
        val ws = result[1] as VMessBean
        assertEquals("ws", ws.type)
        assertEquals("/fixture", ws.path)
        assertEquals("cdn.example.net", ws.sni)
    }

    @Test fun quicOptionsAndPortHoppingArePreserved() {
        val yaml = """
            proxies:
              - {name: HY2, type: hysteria2, server: example.org, port: 443, ports: "20000-20010", password: fixture, obfs-password: salamander, up: "20 Mbps", down: "50 Mbps"}
              - {name: TUIC, type: tuic, server: example.net, port: 443, uuid: 00000000-0000-4000-8000-000000000001, password: fixture, congestion-controller: bbr, udp-relay-mode: native}
        """.trimIndent()
        val result = SubscriptionClashParser.parse(yaml, mutableListOf())
        val hy = result[0] as HysteriaBean
        assertEquals(2, hy.protocolVersion.toInt())
        assertEquals("20000-20010", hy.serverPorts)
        assertEquals("fixture", hy.authPayload)
        assertEquals("salamander", hy.obfuscation)
        assertEquals(20, hy.uploadMbps.toInt())
        assertEquals(50, hy.downloadMbps.toInt())
        val tuic = result[1] as TuicBean
        assertEquals("fixture", tuic.token)
        assertEquals("bbr", tuic.congestionController)
        assertEquals("native", tuic.udpRelayMode)
    }

    @Test fun standardScalarTagsWorkAndArbitraryJavaTagsAreRejected() {
        val input = """
            proxies:
              - {name: !!str 123, type: socks5, server: example.org, port: 1080, username: !!str 001, password: fixture}
        """.trimIndent()
        val item = SubscriptionClashParser.parse(input, mutableListOf()).single() as SOCKSBean
        assertEquals("123", item.name)
        assertEquals("001", item.username)
        val rejected = "proxies: []\nignored: !!java.util.ArrayList []"
        assertThrows(YAMLException::class.java) { SubscriptionClashParser.parse(rejected, mutableListOf()) }
    }

    @Test fun malformedYamlAndInvalidFieldsKeepDistinctExceptions() = runBlocking {
        assertTrue(runCatching {
            SubscriptionClashParser.parse("proxies: [", mutableListOf())
        }.exceptionOrNull() is YAMLException)
        val invalid = "proxies: [{type: socks5, server: example.org, port: invalid}]"
        assertTrue(runCatching { RawUpdater.parseRaw(invalid) }.exceptionOrNull() is NumberFormatException)
        assertTrue(requireNotNull(RawUpdater.parseRaw("proxies: []")).isEmpty())
    }
}
