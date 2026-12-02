package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class DnsHijackPolicyTest {
    @Test fun detectsReplacedOrShadowedHijackPrefix() {
        val sniff = """{"action":"sniff","inbound":["tun-in"],"sniffer":["dns"]}"""
        val protocol = """{"action":"hijack-dns","protocol":["dns"]}"""
        val port = """{"action":"hijack-dns","port":[53]}"""
        val other = """{"action":"route","outbound":"direct"}"""
        val expected = JsonParser.parseString("[$sniff,$protocol,$port]").asJsonArray
        fun check(rules: String) = DnsHijackPolicy.retainsGeneratedHead(
            JsonParser.parseString("""{"route":{"rules":[$rules]}}""").asJsonObject, expected)
        assertTrue(check("$sniff,$protocol,$port,$other"))
        assertFalse(check("$other,$sniff,$protocol,$port"))
        assertFalse(check("$sniff,$port,$protocol"))
        assertFalse(check("$sniff,$protocol"))
        assertFalse(check("$sniff,$protocol,${port.replace("53", "5353")}"))
        assertTrue(DnsHijackPolicy.retainsGeneratedHead(
            JsonParser.parseString("{}").asJsonObject, com.google.gson.JsonArray()))
    }

    @Test fun allModesWithAndWithoutGeneralSniffing() {
        for (general in listOf(false, true)) {
            for ((mode, protocol, port) in listOf(
                Triple("both", true, true),
                Triple("protocol", true, false),
                Triple("port", false, true),
                Triple("off", false, false),
                Triple("unknown", false, false)
            )) {
                val sniff = if (general) DnsHijackPolicy.Sniff.ALL else if (protocol)
                    DnsHijackPolicy.Sniff.DNS_ONLY else DnsHijackPolicy.Sniff.NONE
                assertEquals(DnsHijackPolicy.Plan(sniff, protocol, port),
                    DnsHijackPolicy.plan(mode, general))
            }
        }
    }
}
