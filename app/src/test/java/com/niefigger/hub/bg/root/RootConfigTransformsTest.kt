package com.niefigger.hub.bg.root

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class RootConfigTransformsTest {
    private val gson = GsonBuilder().serializeNulls().setPrettyPrinting().create()
    private fun tun(json: String) = JsonParser.parseString(json).asJsonObject.getAsJsonArray("inbounds")[0].asJsonObject
    private fun values(json: String, key: String) = tun(json).getAsJsonArray(key).map { it.asString }
    private val ipv4 = """{"inbounds":[{"type":"tun","interface_name":"asterisk0","address":["172.19.0.1/30"],"route_exclude_address":"10.0.0.0/8"}]}"""
    private val dual = """{"inbounds":[{"type":"tun","interface_name":"asterisk0","address":["172.19.0.1/30","fd00::1/126"],"route_exclude_address":["10.0.0.0/8","169.254.0.0/16"]}]}"""
    private val socks = """{"inbounds":[{"type":"socks","tag":"socks-in","listen":"127.0.0.1","listen_port":1080}],"other":null}"""

    @Test fun phoneOnlyKeepsExistingRouteExclusions() {
        val result = withRootTunDownstreams(ipv4, "asterisk0", emptyList(), emptyList(), emptyList(), gson) { fail("No exclusions expected") }
        assertEquals(listOf("lo"), values(result, "include_interface"))
        assertEquals("10.0.0.0/8", tun(result).get("route_exclude_address").asString)
    }

    @Test fun ipv4AddsOnlyCanonicalLocalSubnetsAndFixedExceptions() {
        var observed = emptyList<String>()
        val result = withRootTunDownstreams(ipv4, "asterisk0", listOf("ap0", "usb0"),
            listOf("15:ap0:192.168.43.171/25", "16:usb0:10.42.3.65/26", "17:ap0:", "18:ap0:bad"),
            listOf("fd12::/64"), gson) { observed = it }
        val added = listOf("255.255.255.255/32", "169.254.0.0/16", "224.0.0.0/24", "192.168.43.128/25", "10.42.3.64/26")
        assertEquals(listOf("lo", "ap0", "usb0"), values(result, "include_interface"))
        assertEquals(listOf("10.0.0.0/8") + added, values(result, "route_exclude_address"))
        assertEquals(added, observed)
    }

    @Test fun dualStackAddsIpv6AndDeduplicatesExistingExclusions() {
        val result = withRootTunDownstreams(dual, "asterisk0", listOf("ap0"),
            listOf("15:ap0:192.168.43.1/24", "15:ap0:192.168.43.2/24"), listOf("fd12::/64", "fd12::/64"), gson) {}
        assertEquals(listOf("10.0.0.0/8", "169.254.0.0/16", "255.255.255.255/32",
            "224.0.0.0/24", "192.168.43.0/24", "fe80::/10", "ff02::/16", "fd12::/64"),
            values(result, "route_exclude_address"))
    }

    @Test fun otherTunConfigIsReturnedVerbatim() {
        val raw = """ { "inbounds": [{"type":"tun","interface_name":"custom0"}] } """
        assertEquals(raw, withRootTunDownstreams(raw, "asterisk0", listOf("ap0"), emptyList(), emptyList(), gson) { fail("Unexpected rewrite") })
    }

    @Test fun flowMetadataReplacesOnlyPrivateInboundUsers() {
        val result = withRootFlowMetadata(socks, "test-token", gson, "__asterisk_flow_v1") { 1080 }
        val expected = """{"inbounds":[{"type":"socks","tag":"socks-in","listen":"127.0.0.1","listen_port":1080,"users":[{"username":"__asterisk_flow_v1","password":"test-token"}]}],"other":null}"""
        assertEquals(gson.toJson(JsonParser.parseString(expected)), result)
    }

    @Test fun flowMetadataRejectsWrongTypeAddressPortOrMissingTag() {
        for (json in listOf(socks.replace("\"type\":\"socks\"", "\"type\":\"http\""),
            socks.replace("127.0.0.1", "0.0.0.0"), socks.replace("1080", "1081"),
            socks.replace("socks-in", "different"))) {
            val failure = runCatching { withRootFlowMetadata(json, "test-token", gson, "__asterisk_flow_v1") { 1080 } }
            assertTrue(failure.isFailure)
        }
        var portReads = 0
        runCatching { withRootFlowMetadata(socks.replace("127.0.0.1", "0.0.0.0"), "test-token", gson, "__asterisk_flow_v1") { portReads++; 1080 } }
        assertEquals(0, portReads)
    }
}
