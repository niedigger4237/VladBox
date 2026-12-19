package com.niefigger.hub.fmt.wireguard

import com.niefigger.hub.subscription.parse.SubscriptionJsonParser
import com.niefigger.hub.fmt.describeChainTransport
import com.niefigger.hub.fmt.ProxyChainTransportPolicy.Network
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProtonTcpJsonTest {
    @Test fun archivedS14ProfileCannotReachStableRuntime() {
        val archived = ProtonTcpJson.parse(source(), "fixture").apply {
            wgTransport = "proton_tcp_byedpi"
            wgTcpByeDpiStrategy = "adaptive"
        }
        val restored = archived.clone()
        assertEquals("proton_tcp_byedpi", restored.wgTransport)
        assertEquals("adaptive", restored.wgTcpByeDpiStrategy)
        assertTrue(runCatching { buildSingBoxEndpointWireguardBean(restored) }.isFailure)
        assertTrue(runCatching { ProtonTcpJson.parse(source().put("transport", "proton_tcp_byedpi"), "fixture") }.isFailure)
        restored.wgTransport = "proton_tcp"
        restored.wgTcpByeDpiStrategy = ""
        assertEquals("proton_tcp", buildSingBoxEndpointWireguardBean(restored).transport)
    }
    private fun source() = JSONObject("""{"type":"wireguard","tag":"Proton CH","transport":"proton_tcp","address":["10.2.0.2/32"],"private_key":"fixture","peers":[{"address":"192.0.2.1","port":443,"public_key":"fixture-peer","allowed_ips":["0.0.0.0/0"],"persistent_keepalive_interval":25}]}""")
    @Test fun nativeEndpointIsEditableAndRoundTrips() {
        val bean = SubscriptionJsonParser.parseJSON(source()).single() as WireGuardBean
        assertEquals("Proton CH", bean.name)
        assertEquals("proton_tcp", bean.wgTransport)
        val restored = ProtonTcpJson.parse(JSONObject(ProtonTcpJson.export(bean)), bean.name)
        assertEquals(bean.serverAddress, restored.serverAddress)
        assertEquals(bean.serverPort, restored.serverPort)
        assertEquals(bean.privateKey, restored.privateKey)
        assertEquals(bean.wgTransport, restored.wgTransport)
        assertEquals(Network.TCP, describeChainTransport(restored, "test").requires)
        assertEquals(setOf(Network.TCP, Network.UDP), describeChainTransport(restored, "test").provides)
    }
    @Test fun stealthRetainsSniAcrossNativeJsonAndStorage() {
        for (name in listOf("auto", "cover.example")) {
            val input = source().put("transport", "proton_stealth").put("proton_stealth_server_name", name)
            val bean = SubscriptionJsonParser.parseJSON(input).single() as WireGuardBean
            assertEquals("proton_stealth", bean.wgTransport)
            assertEquals(name, bean.wgStealthServerName)
            val restored = ProtonTcpJson.parse(JSONObject(ProtonTcpJson.export(bean)), bean.name)
            assertEquals(name, restored.wgStealthServerName)
            assertEquals(name, bean.clone().wgStealthServerName)
            assertEquals("proton_stealth", buildSingBoxEndpointWireguardBean(restored).transport)
            assertEquals(name, buildSingBoxEndpointWireguardBean(restored).proton_stealth_server_name)
            assertEquals(Network.TCP, describeChainTransport(restored, "test").requires)
            assertTrue(runCatching { WireGuardConf.export(restored) }.isFailure)
        }
        for (name in listOf("", "https://cover.example", "192.0.2.1")) {
            assertTrue(runCatching { ProtonTcpJson.parse(source().put("transport", "proton_stealth").put("proton_stealth_server_name", name), "") }.isFailure)
        }
        assertTrue(runCatching { ProtonTcpJson.parse(source().put("proton_stealth_server_name", "auto"), "") }.isFailure)
    }
    @Test fun advancedStealthSettingsRoundTrip() {
        val node = source().put("transport","proton_stealth").put("proton_stealth_server_name","auto")
            .put("proton_stealth_padding",128).put("proton_stealth_fragment",true)
            .put("proton_stealth_fingerprint","chrome_133").put("proton_stealth_timeout",10)
        val restored = ProtonTcpJson.parse(JSONObject(ProtonTcpJson.export(ProtonTcpJson.parse(node,""))),"")
        assertEquals(128, restored.wgStealthPadding)
        assertTrue(restored.wgStealthFragment)
        assertEquals("chrome_133", restored.wgStealthFingerprint)
        assertEquals(10, restored.wgStealthTimeout)
        assertTrue(runCatching { ProtonTcpJson.parse(node.put("proton_stealth_fingerprint","go"),"") }.isFailure)
        assertTrue(runCatching { ProtonTcpJson.parse(node.put("proton_stealth_padding",0).put("proton_stealth_timeout",31),"") }.isFailure)
    }
    @Test fun stealthRecordFragmentIsOptInAndRoundTrips() {
        val node = source().put("transport", "proton_stealth").put("proton_stealth_server_name", "auto")
        val defaults = ProtonTcpJson.parse(node, "")
        assertFalse(defaults.wgStealthRecordFragment)
        assertNull(buildSingBoxEndpointWireguardBean(defaults).proton_stealth_record_fragment)
        val enabled = ProtonTcpJson.parse(node.put("proton_stealth_record_fragment", true), "")
        assertTrue(enabled.wgStealthRecordFragment)
        assertTrue(enabled.clone().wgStealthRecordFragment)
        val restored = ProtonTcpJson.parse(JSONObject(ProtonTcpJson.export(enabled)), "")
        assertTrue(restored.wgStealthRecordFragment)
        assertEquals(true, buildSingBoxEndpointWireguardBean(restored).proton_stealth_record_fragment)
        assertTrue(runCatching { ProtonTcpJson.parse(source().put("proton_stealth_record_fragment", true), "") }.isFailure)
        assertTrue(runCatching { ProtonTcpJson.parse(node.put("proton_stealth_record_fragment", "true"), "") }.isFailure)
    }
    @Test fun unsupportedOptionsCannotSilentlyDisappear() {
        for (field in listOf("amnezia", "detour", "unknown")) {
            assertTrue(runCatching { ProtonTcpJson.parse(source().put(field, JSONObject()), "") }.isFailure)
        }
        val invalid = source()
        invalid.getJSONArray("peers").getJSONObject(0).put("address", "example.org")
        assertTrue(runCatching { ProtonTcpJson.parse(invalid, "") }.isFailure)
    }
}
