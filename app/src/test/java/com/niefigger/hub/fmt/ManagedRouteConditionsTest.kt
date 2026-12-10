package com.niefigger.hub.fmt

import com.niefigger.hub.config.routing.RouteConditionValidation
import com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions
import com.niefigger.hub.checkEmpty
import com.niefigger.hub.database.RuleEntity
import org.junit.Assert.*
import org.junit.Test

class ManagedRouteConditionsTest {
    private fun parsed(rule: RuleEntity) =
        RouteConditionValidation.parse(rule.domains, rule.ip, rule.source, rule.port, rule.sourcePort)

    @Test fun domainAndDestinationIpSelectorsKeepOrderAndPrivateMatch() {
        val rule = RuleEntity(
            domains = "geosite:ru,full:EXAMPLE.ORG,domain:example.net,keyword:TEST",
            ip = "geoip:private,geoip:ru,192.0.2.0/24,2001:db8::/32"
        )
        val conditions = parsed(rule)
        val options = Rule_DefaultOptions()
        val domainList = options.applyManagedRouteConditions(rule, conditions)
        assertSame(conditions.domains, domainList)
        assertEquals(listOf("example.org"), options.domain)
        assertEquals(listOf("example.net"), options.domain_suffix)
        assertEquals(listOf("test"), options.domain_keyword)
        assertEquals(listOf("geosite:ru", "geoip:ru"), options.rule_set)
        assertEquals(true, options.ip_is_private)
        assertEquals(listOf("192.0.2.0/24", "2001:db8::/32"), options.ip_cidr)
        assertFalse(options.checkEmpty())
    }

    @Test fun destinationAndSourcePortsAddressesAndTransportRemainDistinct() {
        val rule = RuleEntity(
            port = "443,8080:8090,443", sourcePort = "53,:1024,49152:",
            network = "udp", source = "10.0.0.0/8,fd00::1", protocol = "dns,quic"
        )
        val options = Rule_DefaultOptions().apply { user_id = listOf(10001, 10002) }
        assertNull(options.applyManagedRouteConditions(rule, parsed(rule)))
        assertEquals(listOf(443), options.port)
        assertEquals(listOf("8080:8090"), options.port_range)
        assertEquals(listOf(53), options.source_port)
        assertEquals(listOf(":1024", "49152:"), options.source_port_range)
        assertEquals(listOf("10.0.0.0/8", "fd00::1"), options.source_ip_cidr)
        assertEquals(listOf("udp"), options.network)
        assertEquals(listOf("dns", "quic"), options.protocol)
        assertEquals(listOf(10001, 10002), options.user_id)
        assertNull(options.ip_cidr)
        assertNull(options.domain)
    }

    @Test fun absentFieldsStayAbsentAndPrivateOnlyRuleIsNotEmpty() {
        val blank = RuleEntity(domains = " ", sourcePort = "\n")
        val options = Rule_DefaultOptions()
        assertNull(options.applyManagedRouteConditions(blank, parsed(blank)))
        assertTrue(options.checkEmpty())
        for (key in listOf("domain", "rule_set", "ip_cidr", "port", "port_range",
            "source_port", "source_port_range", "source_ip_cidr", "network", "protocol", "user_id")) {
            assertFalse(key, options.asMap().containsKey(key))
        }

        val privateOnly = RuleEntity(ip = "geoip:private")
        val privateOptions = Rule_DefaultOptions()
        assertNull(privateOptions.applyManagedRouteConditions(privateOnly, parsed(privateOnly)))
        assertEquals(true, privateOptions.ip_is_private)
        assertFalse(privateOptions.checkEmpty())
    }
}
