package com.niefigger.hub.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonParser
import org.junit.Assert.*
import org.junit.Test

class ProtonParserTest {
    private val valid = """
        [Interface]
        PrivateKey = BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=
        Address = 10.2.0.2/32
        DNS = 10.2.0.1
        [Peer]
        PublicKey = CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg=
        AllowedIPs = 0.0.0.0/0
        Endpoint = 192.0.2.1:51820
    """.trimIndent()

    private fun parse(text: String) = ProtonParser.parse(ProtonParser.Source("sample.conf", text))

    private fun rejects(text: String, expected: String) {
        try {
            parse(text)
            fail("Expected invalid input")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty(), e.message.orEmpty().contains(expected))
        }
    }

    @Test fun supportsBomCrLfCaseAndInlineComments() {
        val text = "\uFEFF" + valid.replace("[Interface]", "[ INTERFACE ] # comment")
            .replace("[Peer]", "[peer] # comment\n# NL-FREE#12")
            .replace("PrivateKey = BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=", "PRIVATEKEY = BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc= # secret comment")
            .replace("Endpoint = 192.0.2.1:51820", "endpoint = [2001:db8::1]:51820 # endpoint")
            .replace("\n", "\r\n")
        val config = parse(text)
        assertEquals("BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=", config.privateKey)
        assertEquals("NL-FREE#12", config.name)
        assertEquals("2001:db8::1", config.host)
    }

    @Test fun mergesRepeatedListFields() {
        val config = parse(valid.replace("Address = 10.2.0.2/32", "Address = 10.2.0.2/32\nAddress = 2001:db8::2/128")
            .replace("DNS = 10.2.0.1", "DNS = 10.2.0.1\nDNS = 10.2.0.1, 1.1.1.1")
            .replace("AllowedIPs = 0.0.0.0/0", "AllowedIPs = 0.0.0.0/0\nAllowedIPs = ::/0"))
        assertEquals(listOf("10.2.0.2/32", "2001:db8::2/128"), config.addresses)
        assertEquals(listOf("10.2.0.1", "1.1.1.1"), config.dns)
        assertEquals(listOf("0.0.0.0/0", "::/0"), config.allowedIps)
    }

    @Test fun rejectsDuplicateScalarFieldsWithoutLeakingValues() {
        rejects(valid.replace("PrivateKey = BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=", "PrivateKey = secret1\nPrivateKey = secret2"), "Duplicate field")
        rejects(valid + "\nEndpoint = example.com:443", "Duplicate field")
    }

    @Test fun rejectsAmbiguousOrUnsupportedSections() {
        rejects(valid + "\n[Peer]\nPublicKey = other", "Multiple [Peer]")
        rejects(valid + "\n[Interface]", "Unexpected [Interface]")
        rejects(valid.replace("[Interface]", "[Unknown]"), "Unsupported section")
        rejects(valid.replace("[Interface]", "[Interface"), "Invalid section header")
        rejects(valid.replace("[Interface]", ""), "outside a section")
        rejects(valid.replace("[Interface]", "[Peer]"), "must precede")
    }

    @Test fun rejectsMalformedFieldsAndMissingValues() {
        rejects(valid.replace("Address = 10.2.0.2/32", "Address 10.2.0.2/32"), "Expected key")
        rejects(valid.replace("PrivateKey = BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=", "PrivateKey ="), "Missing PrivateKey")
        rejects(valid.replace("AllowedIPs = 0.0.0.0/0", "AllowedIPs = 0.0.0.0/0,,::/0"), "Empty entry")
        rejects(valid + "\nPrivateKey = bad", "wrong section")
    }

    @Test fun validatesEndpointWithoutNetwork() {
        assertEquals("example.com", parse(valid.replace("192.0.2.1:51820", "example.com:443")).host)
        for (endpoint in listOf("256.1.2.3:443", "example.com:0", "example.com:65536",
            "[2001:::1]:443", "example.com:443/path")) {
            try {
                parse(valid.replace("192.0.2.1:51820", endpoint))
                fail("Invalid endpoint accepted")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test fun optionalFieldsAndUnknownExtensionsRemainSupported() {
        val config = parse(valid.replace("DNS = 10.2.0.1", "; DNS omitted\nPostUp = ignored command\nJc = 3"))
        assertTrue(config.dns.isEmpty())
        assertNull(config.presharedKey)
        assertEquals("3", config.awg["jc"])
        assertEquals("sample", config.name)
    }
}
