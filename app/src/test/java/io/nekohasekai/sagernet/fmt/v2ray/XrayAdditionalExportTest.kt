package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayAdditionalExportTest {
    private fun outbound(bean: AbstractBean): JSONObject {
        bean.serverAddress = "example.org"
        bean.serverPort = 443
        bean.initializeDefaultValues()
        val json = XrayJsonExport.build(bean)
        // Mirror v2rayNG's full custom-config recognition gate for every protocol.
        assertTrue(listOf("inbounds", "outbounds", "routing").all { json.has(it) })
        assertEquals(bean.displayName(), json.getString("remarks"))
        assertEquals("AsIs", json.getJSONObject("routing").getString("domainStrategy"))
        assertEquals(0, json.getJSONObject("routing").getJSONArray("rules").length())
        return json.getJSONArray("outbounds").getJSONObject(0)
    }

    @Test fun vmessWebSocketAndTrojanGrpc() {
        val vmess = outbound(VMessBean().apply {
            alterId = 0
            uuid = "00000000-0000-4000-8000-000000000001"
            type = "ws"
            path = "/test"
            host = "cdn.example.org"
            security = "tls"
        })
        assertEquals("vmess", vmess.getString("protocol"))
        assertEquals("ws", vmess.getJSONObject("streamSettings").getString("network"))
        assertEquals("/test", vmess.getJSONObject("streamSettings").getJSONObject("wsSettings").getString("path"))
        val trojan = outbound(TrojanBean().apply {
            password = "test"
            type = "grpc"
            path = "service"
        })
        assertEquals("trojan", trojan.getString("protocol"))
        assertEquals("grpc", trojan.getJSONObject("streamSettings").getString("network"))
        assertEquals("test", trojan.getJSONObject("settings").getString("password"))
        assertEquals("service", trojan.getJSONObject("streamSettings").getJSONObject("grpcSettings").getString("serviceName"))
    }

    @Test fun standardProxyProtocols() {
        val socks = outbound(SOCKSBean().apply { username = "user"; password = "pass" })
        assertEquals("socks", socks.getString("protocol"))
        assertEquals("user", socks.getJSONObject("settings").getString("user"))
        val http = outbound(HttpBean().apply { security = "tls"; username = "user"; password = "pass" })
        assertEquals("http", http.getString("protocol"))
        assertEquals("tls", http.getJSONObject("streamSettings").getString("security"))
        assertEquals("raw", http.getJSONObject("streamSettings").getString("network"))
        val ss = outbound(ShadowsocksBean().apply { method = "aes-256-gcm"; password = "test" })
        assertEquals("shadowsocks", ss.getString("protocol"))
        assertEquals("aes-256-gcm", ss.getJSONObject("settings").getString("method"))
    }

    @Test fun wireguardAndHysteria2() {
        val wg = outbound(WireGuardBean().apply {
            privateKey = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="; peerPublicKey = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="; localAddress = "10.0.0.2"; reserved = "1,2,3"
        })
        assertEquals("wireguard", wg.getString("protocol"))
        assertEquals("10.0.0.2/32", wg.getJSONObject("settings").getJSONArray("address").getString(0))
        assertEquals(3, wg.getJSONObject("settings").getJSONArray("reserved").length())
        val hy = outbound(HysteriaBean().apply { protocolVersion = 2; serverPorts = "8443"; authPayload = "test"; obfuscation = "test-mask" })
        assertEquals("hysteria", hy.getString("protocol"))
        assertEquals(8443, hy.getJSONObject("settings").getInt("port"))
        val stream = hy.getJSONObject("streamSettings")
        assertEquals("test", stream.getJSONObject("hysteriaSettings").getString("auth"))
        assertEquals("salamander", stream.getJSONObject("finalmask").getJSONArray("udp").getJSONObject(0).getString("type"))
    }

    @Test fun httpUpgradeTransportMatchesItsSettings() {
        val profile = outbound(VMessBean().apply {
            alterId = -1
            uuid = "00000000-0000-4000-8000-000000000001"
            type = "httpupgrade"
            host = "example.org"
            path = "/upgrade"
        })
        val stream = profile.getJSONObject("streamSettings")
        assertEquals("httpupgrade", stream.getString("network"))
        assertEquals("/upgrade", stream.getJSONObject("httpupgradeSettings").getString("path"))
    }

    @Test fun rejectsUnsupportedFeatures() {
        assertTrue(runCatching { outbound(ShadowsocksBean().apply { password = "test"; plugin = "obfs-local" }) }.isFailure)
        assertTrue(runCatching { outbound(WireGuardBean().apply { awgJc = 3 }) }.isFailure)
        assertTrue(runCatching { outbound(HysteriaBean().apply { protocolVersion = 2; serverPorts = "443-444"; authPayload = "test" }) }.isFailure)
    }
}
