package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test

class RouteDnsChoiceTest {
    @Test fun metadataRoundTripPreservesOtherFields() {
        val config = RouteDnsChoice.update("""{"ip_version":4}""", "dns-local")
        assertEquals("dns-local", RouteDnsChoice.read(config))
        assertEquals("""{"ip_version":4}""", RouteDnsChoice.clean(config))
        assertEquals("", RouteDnsChoice.update(RouteDnsChoice.update("", "dns-remote"), ""))
    }
    @Test fun onlyDnsCompatibleConditionsAreEligible() {
        val config = RouteDnsChoice.update("", "dns-local")
        fun eligible(config: String, domains: String = "geosite:category-ru", ip: String = "", network: String = "") =
            RouteDnsChoice.eligible(config, domains, emptyList(), ip, "", "", network, "", "")
        assertTrue(eligible(config))
        assertFalse(eligible(config, domains = ""))
        assertFalse(eligible(config, ip = "geoip:ru"))
        assertFalse(eligible(config, network = "udp"))
        assertFalse(eligible(LogicalRulePolicy.update(config, "not")))
        assertFalse(eligible(RouteDnsChoice.update("""{"ip_version":6}""", "dns-local")))
    }
    @Test fun respectsGlobalServerAvailability() {
        assertEquals("dns-local", RouteDnsChoice.resolve("dns-local", false, false))
        assertNull(RouteDnsChoice.resolve("dns-remote", false, false))
        assertEquals("dns-remote", RouteDnsChoice.resolve("dns-remote", true, false))
        assertEquals("dns-local", RouteDnsChoice.resolve("dns-bootstrap", true, false))
        assertEquals("dns-bootstrap", RouteDnsChoice.resolve("dns-bootstrap", true, true))
    }
    @Test fun automaticDnsMustNotDiscardTrafficPredicates() {
        fun eligible(ip: String = "", port: String = "", sourcePort: String = "",
                     network: String = "", source: String = "", protocol: String = "", config: String = "") =
            RouteDnsChoice.eligible(config, "geosite:category-ru", emptyList(), ip, port, sourcePort, network, source, protocol)
        assertTrue(eligible())
        assertFalse(eligible(ip = "geoip:ru"))
        assertFalse(eligible(port = "443"))
        assertFalse(eligible(sourcePort = "1024:65535"))
        assertFalse(eligible(network = "tcp"))
        assertFalse(eligible(source = "192.168.0.0/16"))
        assertFalse(eligible(protocol = "quic"))
        assertFalse(eligible(config = """{"invert":true}"""))
        assertFalse(eligible(config = """{"ip_version":6}"""))
        assertFalse(eligible(config = LogicalRulePolicy.update("", "or")))
    }

    @Test fun dnsApplicationScopeRequiresVpnAndUid() {
        assertTrue(RouteDnsChoice.applicationScopeAvailable(false, false, false))
        assertTrue(RouteDnsChoice.applicationScopeAvailable(true, true, true))
        assertFalse(RouteDnsChoice.applicationScopeAvailable(true, true, false))
        assertFalse(RouteDnsChoice.applicationScopeAvailable(true, false, true))
    }
}
