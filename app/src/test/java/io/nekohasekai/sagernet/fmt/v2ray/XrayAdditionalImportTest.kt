package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayAdditionalImportTest {
    private fun <T : AbstractBean> ready(bean: T): T = bean.apply {
        serverAddress = "example.org"
        serverPort = 443
        name = "Fixture"
        initializeDefaultValues()
    }
    private fun roundTrip(bean: AbstractBean, format: XrayJsonExport.Format): AbstractBean {
        val restored = XrayJsonImport.parse(XrayJsonExport.build(bean, format)).single()
        assertEquals(bean.javaClass, restored.javaClass)
        assertEquals(bean.serverAddress, restored.serverAddress)
        assertEquals(bean.serverPort, restored.serverPort)
        assertEquals(bean.name, restored.name)
        return restored
    }

    @Test fun proxyProtocolsInBothFormats() {
        for (format in XrayJsonExport.Format.entries) {
            val ss = roundTrip(ready(ShadowsocksBean().apply {
                method = "aes-256-gcm"; password = "fixture"
            }), format) as ShadowsocksBean
            assertEquals("aes-256-gcm", ss.method)
            assertEquals("fixture", ss.password)
            val socks = roundTrip(ready(SOCKSBean().apply {
                username = "user"; password = "pass"
            }), format) as SOCKSBean
            assertEquals("user", socks.username)
            assertEquals("pass", socks.password)
            val http = roundTrip(ready(HttpBean().apply {
                username = "user"; password = "pass"; security = "tls"; sni = "example.net"
            }), format) as HttpBean
            assertEquals("tls", http.security)
            assertEquals("example.net", http.sni)
            assertEquals("user", http.username)
            assertEquals("pass", http.password)
        }
    }

    @Test fun wireguardAndReservedBytes() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
        for (format in XrayJsonExport.Format.entries) {
            val wg = roundTrip(ready(WireGuardBean().apply {
                privateKey = key; peerPublicKey = key; peerPreSharedKey = key
                localAddress = "10.0.0.2/32,fd00::2/128"
                wgAllowedIps = "0.0.0.0/0,::/0"
                persistentKeepalive = 19; mtu = 1380; reserved = "1,2,255"
            }), format) as WireGuardBean
            assertEquals(key, wg.privateKey)
            assertEquals(key, wg.peerPublicKey)
            assertEquals(key, wg.peerPreSharedKey)
            assertEquals("10.0.0.2/32,fd00::2/128", wg.localAddress)
            assertEquals("0.0.0.0/0,::/0", wg.wgAllowedIps)
            assertEquals("1,2,255", wg.reserved)
            assertEquals(1380, wg.mtu.toInt())
            assertEquals(19, wg.persistentKeepalive.toInt())
            assertFalse(wg.isAmnezia)
        }
    }

    @Test fun hysteria2Salamander() {
        val hy = roundTrip(ready(HysteriaBean().apply {
            protocolVersion = 2; serverPorts = "443"; authPayload = "fixture"
            sni = "example.net"; obfuscation = "mask"
        }), XrayJsonExport.Format.MODERN) as HysteriaBean
        assertEquals("443", hy.serverPorts)
        assertEquals("fixture", hy.authPayload)
        assertEquals("example.net", hy.sni)
        assertEquals("mask", hy.obfuscation)
        assertEquals("salamander", hy.hy2ObfsType)
    }

    @Test fun refusesAmbiguousAndUnsupportedSettings() {
        val examples = listOf(
            """{"protocol":"socks","settings":{"servers":[{"address":"a.example","port":1080},{"address":"b.example","port":1080}]}}""",
            """{"protocol":"http","settings":{"address":"a.example","port":443,"user":"u","pass":"p","users":[{"user":"v","pass":"q"}]}}""",
            """{"protocol":"shadowsocks","settings":{"address":"a.example","port":443,"method":"aes-256-gcm","password":"p","plugin":"custom"}}""",
            """{"protocol":"socks","settings":{"address":"a.example","port":443},"streamSettings":{"security":"tls"}}""",
            """{"protocol":"hysteria","settings":{"version":1,"address":"a.example","port":443}}"""
        )
        for (json in examples) assertTrue(runCatching { XrayJsonImport.parse(JSONObject(json)) }.isFailure)
    }
}
