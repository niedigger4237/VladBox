package com.niefigger.hub.fmt

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.niefigger.hub.IPv6Mode
import com.niefigger.hub.bg.TunAddressPlan
import org.junit.Assert.*
import org.junit.Test

class ManagedConfigValidationTest {
    private val tun = TunAddressPlan.legacy()
    private val plan = ManagedInboundPolicy.Plan(
        vpn = true, rootTun = false, tproxy = false, socksHelper = false,
        test = false, mixedPort = 2080, socksPort = 2081, tproxyPort = 2082,
    )
    private fun fixture(addresses: String = """["${tun.cidr4}","${tun.cidr6}"]""") = """
        {"dns":{"servers":[{"tag":"dns-direct","type":"udp","server":"1.1.1.1"}],"final":"dns-direct"},
        "route":{"final":"direct","rules":[]},"outbounds":[{"type":"direct","tag":"direct"}],
        "inbounds":[{"type":"mixed","tag":"mixed-in","listen_port":2080},
                    {"type":"tun","tag":"tun-in","address":$addresses}]}
    """.trimIndent()
    private fun parse(json: String) = JsonParser.parseString(json).asJsonObject
    private val prefix get() = JsonParser.parseString("""[{"action":"hijack-dns","port":[53]}]""").asJsonArray

    @Test fun runtimeChecksPrefixBeforeSrsAndReturnsTheValidatedObject() {
        val json = fixture()
        val calls = mutableListOf<String>()
        var checked: JsonObject? = null
        val merged = validateManagedConfig(json, false, false, plan, prefix, tun, IPv6Mode.ENABLE,
            { calls += "hijack" }) { calls += "srs"; checked = it }
        assertEquals(listOf("hijack", "srs"), calls)
        assertSame(checked, merged)
        assertEquals(parse(json), merged)
    }

    @Test fun urlTestAndExportSkipRuntimeChecksButRetainReferenceAndModernValidation() {
        val json = """{"dns":{"servers":[{"type":"local","tag":"local"}],"final":"local"},"route":{}}"""
        for ((test, export) in listOf(true to false, false to true)) {
            fun check(raw: String) = validateManagedConfig(raw, test, export, plan, prefix, null,
                IPv6Mode.ENABLE, { error("Unexpected runtime warning") }, { error("Unexpected SRS check") })
            assertEquals(parse(json), check(json))
            val reference = runCatching { check(json.replace("\"final\":\"local\"", "\"final\":\"missing\"")) }
            assertTrue(reference.exceptionOrNull()?.message.orEmpty().contains("dns.final"))
            val modern = runCatching { check(json.replace("\"type\":\"local\",", "")) }
            assertTrue(modern.exceptionOrNull()?.message.orEmpty().contains("typed DNS server"))
        }
    }

    @Test fun inboundAndReferenceFailuresPrecedeWarningAndSrs() {
        fun check(raw: String) = validateManagedConfig(raw, false, false, plan, prefix, tun,
            IPv6Mode.ENABLE, { error("Warning must not run") }, { error("SRS must not run") })
        val invalid = fixture().replace("\"final\":\"dns-direct\"", "\"final\":\"missing\"")
        val inbound = runCatching { check(invalid.replace("2080", "2089")) }.exceptionOrNull()
        assertTrue(inbound?.message.orEmpty().contains("Managed inbound mixed-in port"))
        val reference = runCatching { check(invalid) }.exceptionOrNull()
        assertTrue(reference?.message.orEmpty().contains("dns.final"))
    }

    @Test fun modernFailurePrecedesSrsAndSrsFailurePrecedesTunAddressCheck() {
        val invalidTun = fixture("""["192.0.2.1/28"]""")
        val calls = mutableListOf<String>()
        val modern = runCatching {
            validateManagedConfig(invalidTun.replace("\"type\":\"udp\",", ""), false, false, plan,
                prefix, tun, IPv6Mode.ENABLE, { calls += "hijack" }) { calls += "srs" }
        }.exceptionOrNull()
        assertTrue(modern?.message.orEmpty().contains("typed DNS server"))
        assertEquals(listOf("hijack"), calls)
        val failure = IllegalStateException("missing SRS")
        val srs = runCatching {
            validateManagedConfig(invalidTun, false, false, plan, JsonArray(), tun,
                IPv6Mode.ENABLE, { error("Unexpected warning") }) { throw failure }
        }.exceptionOrNull()
        assertSame(failure, srs)
        val address = runCatching {
            validateManagedConfig(invalidTun, false, false, plan, JsonArray(), tun,
                IPv6Mode.ENABLE, { error("Unexpected warning") }) {}
        }.exceptionOrNull()
        assertTrue(address?.message.orEmpty().contains("Custom TUN address override conflicts"))
    }

    @Test fun managedTunAddressValidationPreservesIpv4OnlyAndExactDualStackOrder() {
        fun check(raw: String, mode: Int) = validateManagedConfig(raw, false, false, plan, JsonArray(),
            tun, mode, { error("Unexpected warning") }) {}
        val ipv4 = fixture("""["${tun.cidr4}"]""")
        assertEquals(parse(ipv4), check(ipv4, IPv6Mode.DISABLE))
        val dual = fixture()
        assertEquals(parse(dual), check(dual, IPv6Mode.ENABLE))
        for ((json, mode) in listOf(dual to IPv6Mode.DISABLE, ipv4 to IPv6Mode.ENABLE,
            fixture("""["${tun.cidr6}","${tun.cidr4}"]""") to IPv6Mode.PREFER)) {
            val failure = runCatching { check(json, mode) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("Custom TUN address override conflicts"))
        }
    }
}
