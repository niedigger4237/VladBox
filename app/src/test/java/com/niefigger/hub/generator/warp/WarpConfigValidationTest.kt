package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.validation.WarpConfigValidation
import org.junit.Assert.*
import org.junit.Test

class WarpConfigValidationTest {
    private fun reject(block: () -> Unit) {
        try {
            block()
            fail("Invalid configuration must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun networkBounds() {
        WarpConfigValidation.network(1280, 0, true)
        WarpConfigValidation.network(576, 65535, false)
        WarpConfigValidation.network(65535, null, true)
        reject { WarpConfigValidation.network(1279, null, true) }
        reject { WarpConfigValidation.network(575, null, false) }
        reject { WarpConfigValidation.network(65536, null, false) }
        reject { WarpConfigValidation.network(1280, -1, true) }
        reject { WarpConfigValidation.network(1280, 65536, true) }
    }

    @Test fun acceptsLiteralAndDomainEndpoints() {
        for (endpoint in listOf("162.159.192.1:2408", "engage.cloudflareclient.com:2408",
            "[2001:db8::1]:443", "[::1]:2408", "example.com:65535")) {
            assertEquals(endpoint, WarpConfigValidation.endpoint(endpoint))
        }
        assertEquals("example.com:443", WarpConfigValidation.endpoint(" example.com:00443 "))
    }

    @Test fun rejectsMalformedEndpoints() {
        for (endpoint in listOf("", "example.com", "example.com:0", "example.com:65536",
            "256.1.2.3:443", "1.2.3:443", "2001:db8::1:443", "[example.com]:443",
            "[2001:::1]:443", "[fe80::1%eth0]:443", "https://example.com:443",
            "user@example.com:443", "example.com:abc", "example.com:443/path",
            "example.com:443\nDNS = 1.1.1.1")) {
            reject { WarpConfigValidation.endpoint(endpoint) }
        }
    }

    @Test fun validatesDomainsWithoutNetwork() {
        assertEquals("example.com", WarpConfigValidation.domain("example.com"))
        assertEquals("xn--bcher-kva.example", WarpConfigValidation.domain("bücher.example"))
        for (domain in listOf("", "https://example.com", "a..b", "example.com:443", "-bad.example",
            "bad label.example", "example.com/path")) {
            reject { WarpConfigValidation.domain(domain) }
        }
    }

    @Test fun canonicalizesAwgRangesAndOmitsZero() {
        assertEquals(mapOf("ContentPaddingAddition" to "27-97", "RekeyAfterTime" to "120",
            "MaxHandshakeAttempts" to "4294967295"),
            WarpConfigValidation.ranges(mapOf("ContentPaddingAddition" to "027-097",
                "RekeyAfterTime" to "120", "RekeyTimeout" to "0-0", "RejectAfterTime" to "",
                "KeepaliveTimeout" to "0", "MaxHandshakeAttempts" to "4294967295")))
        assertEquals(mapOf("RekeyTimeout" to "5-5"), WarpConfigValidation.ranges(mapOf("RekeyTimeout" to "5-5")))
    }

    @Test fun rejectsMalformedOrUnorderedRanges() {
        for (value in listOf("10-5", "-1", "4294967296", "1-4294967296", "1-2-3",
            "1.5", "1e2", "1 - 2", "1-2\nJc = 99", "9999999999999999999999999999")) {
            reject { WarpConfigValidation.ranges(mapOf("RekeyTimeout" to value)) }
        }
        reject { WarpConfigValidation.ranges(mapOf("Unknown" to "10")) }
    }

    @Test fun randomTrailersAreOptInForWarp() {
        assertFalse(WarpGenerator.Settings().randomTrailers)
    }
}
