package com.niefigger.hub.fmt

import com.niefigger.hub.config.dns.DnsRoutingPolicy
import com.niefigger.hub.config.dns.DnsRuleStrategy
import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions
import com.niefigger.hub.database.RuleEntity
import com.niefigger.hub.makeSingBoxRule

/** Stage DNS entries for a traffic rule; the caller owns acceptance and publication. */
internal fun appendRouteDerivedDnsRules(
    pendingDnsRules: MutableList<DNSRule_DefaultOptions>, rule: RuleEntity,
    uidList: List<Int>, domainList: List<String>?, isVPN: Boolean,
    dnsRouting: DnsRoutingPolicy.Plan, bootstrapAvailable: Boolean,
    enableDnsRouting: Boolean, useFakeDns: Boolean, resolvedOutboundTag: String,
    onPaused: (RouteDnsChoice.Pause) -> Unit,
) {
    fun makeDnsRuleObj(): DNSRule_DefaultOptions {
        return DNSRule_DefaultOptions().apply {
            if (uidList.isNotEmpty()) user_id = uidList
            domainList?.let { makeSingBoxRule(it) }
        }
    }

    val dnsChoice = try {
        RouteDnsChoice.validatedTarget(rule.config)
    } catch (e: Exception) {
        throw IllegalArgumentException("Routing rule ${rule.displayName()}: invalid DNS target", e)
    }
    val eligibleConditions = RouteDnsChoice.eligible(rule.config, rule.domains, rule.packages, rule.ip, rule.port,
        rule.sourcePort, rule.network, rule.source, rule.protocol)
    val applicationScope = RouteDnsChoice.applicationScopeAvailable(
        rule.packages.isNotEmpty(), isVPN, uidList.isNotEmpty())
    if (dnsChoice.isNotEmpty()) {
        val decision = RouteDnsChoice.explicit(dnsChoice, eligibleConditions, applicationScope,
            dnsRouting.useRemote, bootstrapAvailable)
        if (decision.pause != null) {
            onPaused(decision.pause)
        } else {
            pendingDnsRules += makeDnsRuleObj().apply {
                if (decision.rcode != null) {
                    action = "predefined"
                    rcode = decision.rcode
                } else {
                    action = "route"
                    server = requireNotNull(decision.server)
                }
            }
        }
    } else if (enableDnsRouting && eligibleConditions && applicationScope) {
        val target = dnsRouting.automaticTarget(rule.outbound, resolvedOutboundTag)
        if (target == "block") {
            pendingDnsRules += makeDnsRuleObj().apply {
                action = "predefined"
                rcode = "NOERROR"
            }
        } else if (target != null) {
            // Both default Proxy and a pinned proxy profile can use FakeDNS.
            if (rule.outbound >= 0L && useFakeDns) pendingDnsRules += makeDnsRuleObj().apply {
                server = "dns-fake"
                query_type = DnsRuleStrategy.fakeQueryTypes
                inbound = listOf("tun-in")
            }
            pendingDnsRules += makeDnsRuleObj().apply {
                server = target
            }
        }
    }
}
