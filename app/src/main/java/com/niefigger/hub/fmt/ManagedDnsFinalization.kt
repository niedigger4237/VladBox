package com.niefigger.hub.fmt

import com.niefigger.hub.config.dns.DnsRuleStrategy
import com.niefigger.hub.SingBoxOptions.DNSOptions
import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions
import com.niefigger.hub.SingBoxOptions.DNSServerOptions
import com.niefigger.hub.makeSingBoxRule

/** Complete non-test DNS rules without reordering the already assembled entries. */
internal fun finishManagedDnsRules(
    dns: DNSOptions, useFakeDns: Boolean, domainListDNSDirectForce: List<String>,
) {
    // FakeDNS obj
    if (useFakeDns) {
        dns.servers.add(DNSServerOptions().apply {
            type = "fakeip"
            tag = "dns-fake"
            inet4_range = "198.18.0.0/15"
         })
        dns.rules.add(DNSRule_DefaultOptions().apply {
            inbound = listOf("tun-in")
            server = "dns-fake"
            query_type = DnsRuleStrategy.fakeQueryTypes
            disable_cache = true
        })
    }
    // force bypass (always top DNS rule)
    // (the old "outbound: any -> dns-direct" loop guard is replaced by
    //  per-outbound domain_resolver + route.default_domain_resolver)
    if (domainListDNSDirectForce.isNotEmpty()) {
        dns.rules.add(0, DNSRule_DefaultOptions().apply {
            makeSingBoxRule(domainListDNSDirectForce.toHashSet().toList())
            server = "dns-direct"
        })
    }
}
