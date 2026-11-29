package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class RootSystemDnsPolicyTest {
    private val input = """{"dns":{"servers":[{"type":"local","tag":"dns-local"},{"type":"local","tag":"dns-direct"},{"type":"https","tag":"dns-remote","server":"9.9.9.9","domain_resolver":"dns-local"},{"type":"local","tag":"custom"},{"type":"local","tag":"special","prefer_go":true}],"final":"dns-direct"}}"""

    @Test fun rewritesOnlyPlainManagedLocalTransportsWithoutChangingTags() {
        val output = RootSystemDnsPolicy.apply(input, true, true, 29)
        val dns = JsonParser.parseString(output).asJsonObject.getAsJsonObject("dns")
        val servers = dns.getAsJsonArray("servers")
        assertEquals(listOf(RootSystemDnsPolicy.TYPE, RootSystemDnsPolicy.TYPE, "https", "local", "local"),
            servers.map { it.asJsonObject.get("type").asString })
        assertEquals("dns-local", servers[2].asJsonObject.get("domain_resolver").asString)
        assertEquals("dns-direct", dns.get("final").asString)
    }

    @Test fun externalRawAndOlderAndroidRemainUnchanged() {
        assertEquals(input, RootSystemDnsPolicy.apply(input, false, true, 36))
        assertEquals(input, RootSystemDnsPolicy.apply(input, true, false, 36))
        assertEquals(input, RootSystemDnsPolicy.apply(input, true, true, 28))
    }

    @Test fun explicitCustomLocalOptionsAreNotDiscarded() {
        val custom = """{"dns":{"servers":[{"type":"local","tag":"dns-local","prefer_go":true}]}}"""
        assertEquals(custom, RootSystemDnsPolicy.apply(custom, true, true, 36))
    }
}
