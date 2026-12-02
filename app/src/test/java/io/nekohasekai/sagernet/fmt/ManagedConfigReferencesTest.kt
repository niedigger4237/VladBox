package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class ManagedConfigReferencesTest {
    private val fixture = """
    {
      "dns":{"servers":[{"tag":"dns-local","type":"local"},{"tag":"dns-direct","type":"https","domain_resolver":"dns-local"},{"tag":"dns-remote","type":"https","domain_resolver":{"server":"dns-direct"},"detour":"proxy"}],
        "final":"dns-remote","rules":[{"type":"logical","mode":"and","rules":[{"rule_set":"geosite:ru"}],"server":"dns-direct"}]},
      "outbounds":[{"type":"direct","tag":"direct"}],
      "endpoints":[{"type":"wireguard","tag":"proxy","domain_resolver":"dns-direct"}],
      "inbounds":[{"type":"tun","tag":"tun-in","route_exclude_address_set":["geoip:ru"]}],
      "route":{"final":"proxy","default_domain_resolver":"dns-direct","rule_set":[{"tag":"geosite:ru"},{"tag":"geoip:ru"}],
        "rules":[{"rule_set":["geoip:ru"],"outbound":"direct"},{"action":"resolve","server":"dns-local"}]}
    }
    """.trimIndent()

    private fun check(raw: String) = ManagedConfigReferences.check(JsonParser.parseString(raw).asJsonObject)
    private fun rejects(raw: String, expected: String) {
        val failure = runCatching { check(raw) }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure?.message.orEmpty(), failure?.message.orEmpty().contains(expected))
    }
    @Test fun acceptsTypedServersNestedRulesAndWireGuardEndpoint() = check(fixture)
    @Test fun missingDnsServerFails() = rejects(fixture.replace("\"final\":\"dns-remote\"", "\"final\":\"absent\""), "dns.final")
    @Test fun missingSrsInNestedRuleFails() = rejects(fixture.replace("\"rule_set\":\"geosite:ru\"", "\"rule_set\":\"geosite:absent\""), "dns.rules[0].rules[0]")
    @Test fun missingTunSrsFails() = rejects(fixture.replace("\"route_exclude_address_set\":[\"geoip:ru\"]", "\"route_exclude_address_set\":[\"geoip:missing\"]"), "route_exclude_address_set")
    @Test fun missingOutboundFails() = rejects(fixture.replace("\"outbound\":\"direct\"", "\"outbound\":\"absent\""), "route.rules[0].outbound")
    @Test fun resolverCycleFails() = rejects(fixture.replace("\"domain_resolver\":\"dns-local\"", "\"domain_resolver\":\"dns-remote\""), "DNS resolver cycle")
    @Test fun duplicateServerTagsFail() = rejects(fixture.replace("\"tag\":\"dns-local\"", "\"tag\":\"dns-direct\""), "Duplicate tag")

    @Test fun managedRemoteRequiresNetworkTransportAndProxyAfterCustomMerge() {
        val original = """{"tag":"dns-remote","type":"https","domain_resolver":{"server":"dns-direct"},"detour":"proxy"}"""
        fun withRemote(server: String): String {
            assertTrue(fixture.contains(original))
            return fixture.replace(original, server)
        }
        for (type in listOf("udp", "tcp", "tls", "https", "quic", "h3")) {
            check(withRemote(original.replace("https", type)))
        }
        for (type in listOf("local", "dhcp", "fakeip")) {
            rejects(withRemote(original.replace("https", type)), "network DNS transport")
        }
        rejects(withRemote(original.replace(""","detour":"proxy" """.trimEnd(), "")), "managed proxy detour")
        rejects(withRemote(original.replace(""""detour":"proxy"""", """"detour":"direct"""")), "managed proxy detour")
        rejects(withRemote(original.replace(""""detour":"proxy"""", """"detour":null""")), "managed proxy detour")
    }

    @Test fun bootstrapMustRemainIndependentAfterCustomMerge() {
        val original = """{"tag":"dns-bootstrap","type":"https","server":"9.9.9.9","tls":{"enabled":true,"server_name":"dns.quad9.net"}}"""
        fun withBootstrap(server: String) = fixture.replace(
            """{"tag":"dns-local","type":"local"}""",
            """{"tag":"dns-local","type":"local"},$server"""
        )
        check(withBootstrap(original))
        rejects(withBootstrap(original.replace("9.9.9.9", "dns.quad9.net")), "literal IP")
        rejects(withBootstrap(original.replace("\"type\":\"https\"", "\"type\":\"local\"")), "literal IP")
        rejects(withBootstrap(original.replace("\"server\":\"9.9.9.9\"",
            "\"server\":\"9.9.9.9\",\"detour\":\"proxy\"")), "proxy detour")
        rejects(withBootstrap(original.replace("\"server\":\"9.9.9.9\"",
            "\"server\":\"9.9.9.9\",\"domain_resolver\":\"dns-direct\"")), "another DNS resolver")
        rejects(withBootstrap(original.replace("\"enabled\":true", "\"enabled\":true,\"insecure\":true")), "certificate verification")
        rejects(withBootstrap(original.replace("\"enabled\":true", "\"enabled\":false")), "cannot disable TLS")
        rejects(withBootstrap(original.replace("dns.quad9.net", "bad/name")), "TLS server name")
    }

}
