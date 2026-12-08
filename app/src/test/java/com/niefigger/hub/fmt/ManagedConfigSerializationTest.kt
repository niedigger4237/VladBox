package com.niefigger.hub.fmt

import com.google.gson.JsonParser
import com.niefigger.hub.IPv6Mode
import com.niefigger.hub.SingBoxOptions.MyOptions
import com.niefigger.hub.fmt.ChainTrafficMappingPolicy.DialHop
import com.niefigger.hub.fmt.ChainTrafficMappingPolicy.Draft
import com.niefigger.hub.utils.JavaUtil.gson
import org.junit.Assert.*
import org.junit.Test

class ManagedConfigSerializationTest {
    private fun parse(json: String) = JsonParser.parseString(json).asJsonObject

    private fun options() = MyOptions().apply {
        _hack_config_map.putAll(gson.fromJson("""{
            "dns":{"servers":[{"tag":"dns-direct","type":"local"}],"final":"dns-direct"},
            "route":{"final":"proxy","rules":[{"domain_suffix":["generated.example"],"outbound":"proxy"}]},
            "outbounds":[{"tag":"proxy","type":"socks","detour":"hop"},{"tag":"hop","type":"direct"}]
        }""", Map::class.java).entries.associate { (key, value) -> key as String to value })
    }

    @Test fun profileOverrideFollowsGlobalMergeAndRetainsNestedListOperations() {
        val options = options().apply {
            _hack_custom_config = """{"route":{"+rules":[{"domain_suffix":["global.example"],"outbound":"hop"}],"final":"hop"}}"""
        }
        var reads = 0
        val json = serializeManagedConfig(options) {
            reads++
            """{"route":{"rules+":[{"domain_suffix":["profile.example"],"outbound":"hop"}],"final":"proxy"}}"""
        }
        assertEquals(1, reads)
        val route = parse(json).getAsJsonObject("route")
        assertEquals("proxy", route.get("final").asString)
        assertEquals(listOf("global.example", "generated.example", "profile.example"),
            route.getAsJsonArray("rules").map { it.asJsonObject.getAsJsonArray("domain_suffix")[0].asString })
        assertEquals("dns-direct", parse(json).getAsJsonObject("dns").get("final").asString)
        assertEquals("hop", options.asMap()["route"].let { gson.toJsonTree(it).asJsonObject.get("final").asString })
    }

    @Test fun blankProfileJsonPreservesSerializationAndInvalidGlobalDoesNotReadProfile() {
        val options = options()
        assertEquals(gson.toJson(options.asMap()), serializeManagedConfig(options) { " \n " })
        options._hack_custom_config = "{"
        var reads = 0
        val failure = runCatching { serializeManagedConfig(options) { reads++; "" } }
        assertTrue(failure.isFailure)
        assertEquals(0, reads)
    }

    @Test fun mergedTopologyIsAuthoritativeAndExportDoesNotChangeRuntimeTags() {
        val draft = Draft(100, "proxy", listOf(
            DialHop(1, "proxy", "Exit", "SOCKS", false, ChainTrafficLink("hop")),
            DialHop(2, "hop", "Ingress", "Direct", false)
        ), true, true)
        val json = serializeManagedConfig(options()) { "" }
        val merged = parse(json)
        ManagedConfigReferences.check(merged)
        val mappings = ChainTrafficMappingPolicy.finish(listOf(draft), merged)
        assertEquals(listOf("hop", "proxy"), mappings.getValue(100).hops.map { it.outboundTag })
        val exported = parse(ProfileJsonNames.export(json, mapOf("proxy" to "Exit", "hop" to "Ingress")))
        assertEquals("Exit", exported.getAsJsonObject("route").get("final").asString)
        assertEquals("Ingress", exported.getAsJsonArray("outbounds")[0].asJsonObject.get("detour").asString)
        assertEquals("proxy", merged.getAsJsonObject("route").get("final").asString)
        val rewired = serializeManagedConfig(options()) {
            """{"outbounds":[{"tag":"proxy","type":"socks"},{"tag":"hop","type":"direct"}]}"""
        }
        assertTrue(ChainTrafficMappingPolicy.finish(listOf(draft), parse(rewired)).isEmpty())
    }

    @Test fun validationConsumesActualProfileOverrideAndReportsShadowedHijackPrefix() {
        val options = options().apply {
            _hack_custom_config = """{
                "inbounds":[{"type":"mixed","tag":"mixed-in","listen_port":2080}],
                "route":{"+rules":[{"action":"hijack-dns","port":[53]}]}
            }"""
        }
        val plan = ManagedInboundPolicy.Plan(vpn = false, rootTun = false, tproxy = false,
            socksHelper = false, test = false, mixedPort = 2080, socksPort = 2081, tproxyPort = 2082)
        val prefix = JsonParser.parseString("""[{"action":"hijack-dns","port":[53]}]""").asJsonArray
        val calls = mutableListOf<String>()
        fun check(json: String) = validateManagedConfig(json, false, false, plan, prefix, null,
            IPv6Mode.ENABLE, { calls += "hijack" }) { calls += "srs" }

        val unchanged = serializeManagedConfig(options) { "" }
        assertEquals(parse(unchanged), check(unchanged))
        assertEquals(listOf("srs"), calls)

        calls.clear()
        val shadowed = serializeManagedConfig(options) {
            """{"route":{"+rules":[{"domain_suffix":["profile.example"],"outbound":"hop"}]}}"""
        }
        assertEquals(parse(shadowed), check(shadowed))
        assertEquals(listOf("hijack", "srs"), calls)

        calls.clear()
        val invalid = serializeManagedConfig(options) { """{"dns":{"final":"absent"}}""" }
        val failure = runCatching { check(invalid) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("dns.final"))
        assertTrue(calls.isEmpty())
    }
}
