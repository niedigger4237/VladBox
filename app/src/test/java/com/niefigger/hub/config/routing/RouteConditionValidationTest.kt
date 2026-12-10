package com.niefigger.hub.config.routing

import org.junit.Assert.*
import org.junit.Test

class RouteConditionValidationTest {
    @Test fun validPortsAndOpenRanges() {
        val parsed = RouteConditionValidation.ports("0, 443\n8080:8090\r\n:53,1024:,443", "Port")
        assertEquals(listOf(0, 443), parsed.values)
        assertEquals(listOf("8080:8090", ":53", "1024:"), parsed.ranges)
    }

    @Test fun malformedPortCannotDisappearFromAnOtherwiseValidRule() {
        for (bad in listOf("443,abc", "65536", "-1", "80:20", ":", "1:2:3", "80-90", ",,")) {
            assertTrue(bad, runCatching {
                RouteConditionValidation.parse("example.org", "", "", bad, "")
            }.isFailure)
            assertTrue(bad, runCatching {
                RouteConditionValidation.parse("example.org", "", "", "", bad)
            }.isFailure)
        }
    }

    @Test fun numericIpsAndGeoSelectors() {
        val result = RouteConditionValidation.parse(
            "geosite:category-ru, .ru, full:example.org, keyword:fixture, regexp:^example\\.org$",
            "geoip:private, geoip:ru, 192.0.2.1, 192.0.2.0/24, 2001:db8::/32, ::1",
            "10.0.0.0/8, fd00::1", "443", ":1024")
        assertEquals(5, result.domains.size)
        assertEquals(6, result.destinationIps.size)
        assertEquals(2, result.sourceIps.size)
    }

    @Test fun malformedIpsAndDomainConditionsAreRejected() {
        for (bad in listOf("999.1.1.1", "127.01.0.1", "1.2.3.4/33", "2001:db8::/129",
            "2001:::1", "example.org", "fe80::1%eth0", "geoip:", "geosite:ru")) {
            assertTrue(bad, runCatching { RouteConditionValidation.ips(bad, "IP", true) }.isFailure)
        }
        assertTrue(runCatching { RouteConditionValidation.ips("geoip:ru", "Source IP", false) }.isFailure)
        for (bad in listOf("domain:", "full:", "keyword:", "regexp:", "geosite:", "geoip:ru",
            "https://example.org", "example..org", "*.example.org", "foo bar", "geosite:../bad")) {
            assertTrue(bad, runCatching { RouteConditionValidation.domains(bad) }.isFailure)
        }
        assertEquals(listOf(".ru", "localhost", "domain:пример.рф"),
            RouteConditionValidation.domains(".ru,localhost,domain:пример.рф"))
    }
}
