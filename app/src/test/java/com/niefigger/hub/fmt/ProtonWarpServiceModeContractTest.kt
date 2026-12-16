package com.niefigger.hub.fmt

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.niefigger.hub.IPv6Mode
import com.niefigger.hub.Key
import com.niefigger.hub.SingBoxOptions.*
import com.niefigger.hub.config.dns.DnsRoutingPolicy
import org.junit.Assert.*
import org.junit.Test

/** Compose the production inbound, DNS, serialization and runtime graph
 * policies. This is a host-side configuration contract, not a device test.
 */
class ProtonWarpServiceModeContractTest {
    @Test fun bothChainTypesKeepTheirGraphAcrossFiveModesAndDnsPolicies() {
        for (mode in listOf(Key.MODE_VPN, Key.MODE_ROOT_TUN, Key.MODE_ROOT_TUN2SOCKS,
            Key.MODE_ROOT_BPF2SOCKS, Key.MODE_ROOT_TPROXY)) {
            for (awg in listOf(false, true)) for (dnsMode in listOf("direct_only", "direct")) {
                val plan = ManagedInboundPolicy.plan(mode, false, 10808, 10809, 9898)
                val dnsPlan = DnsRoutingPolicy.resolve(dnsMode, false, false)
                val inner = """{"type":"wireguard","tag":"proxy","detour":"outer"}"""
                val outer = if (awg) """{"type":"wireguard","tag":"outer","amnezia":{}}"""
                    else """{"type":"masque","tag":"outer"}"""
                val chain = ProtonWarpRuntimeFence.Chain("proxy", "outer", inner, outer, awg)
                val options = MyOptions().apply {
                    inbounds = managedInbounds(plan, "127.0.0.1", {}, {})
                    endpoints = mutableListOf(CustomSingBoxOption(inner))
                    outbounds = mutableListOf(Outbound().apply { type = "direct"; tag = "direct" })
                    if (awg) endpoints.add(CustomSingBoxOption(outer)) else outbounds.add(CustomSingBoxOption(outer))
                    route = RouteOptions().apply {
                        final_ = "proxy"
                        default_domain_resolver = "dns-direct"
                        rules = mutableListOf()
                        rule_set = mutableListOf()
                    }
                    dns = DNSOptions().apply {
                        servers = mutableListOf()
                        rules = mutableListOf()
                        final_ = dnsPlan.finalServer
                    }
                    appendManagedDnsServers(dns, DnsRoutingPolicy.servers(dnsPlan, "9.9.9.9") { "1.1.1.1" }, null)
                }
                val raw = serializeManagedConfig(options) { "" }
                val merged = validateManagedConfig(raw, false, false, plan, JsonArray(), null,
                    IPv6Mode.ENABLE, { error("Unexpected hijack change") }) {}
                ProtonWarpRuntimeFence.check(merged, listOf(chain))
                val tags = merged.getAsJsonArray("inbounds").map { it.asJsonObject.get("tag").asString }
                assertEquals(plan.entryTags.toSet(), tags.toSet())
                assertEquals("proxy", merged.getAsJsonObject("route").get("final").asString)
                val dns = merged.getAsJsonObject("dns")
                assertEquals(dnsPlan.finalServer, dns.get("final").asString)
                val remote = dns.getAsJsonArray("servers").map { it.asJsonObject }
                    .singleOrNull { it.get("tag").asString == "dns-remote" }
                assertEquals(dnsPlan.useRemote, remote != null)
                if (remote != null) assertEquals("proxy", remote.get("detour").asString)

                // The actual post-merge validation must reject an outer-hop route.
                val changed = JsonParser.parseString(serializeManagedConfig(options) {
                    """{"route":{"final":"outer"}}"""
                }).asJsonObject
                assertTrue(runCatching { ProtonWarpRuntimeFence.check(changed, listOf(chain)) }.isFailure)
            }
        }
    }
}
