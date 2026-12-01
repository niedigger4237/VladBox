package io.nekohasekai.sagernet.bg.proto

import org.junit.Assert.*
import org.junit.Test

class ClashRequestPolicyTest {
    @Test fun boundedReadAcceptsExactLimitAndEmptyBody() {
        assertEquals("", ClashRequestPolicy.readBounded(java.io.StringReader(""), 4))
        assertEquals("abcd", ClashRequestPolicy.readBounded(java.io.StringReader("abcd"), 4))
        val large = "x".repeat(8193)
        assertEquals(large, ClashRequestPolicy.readBounded(java.io.StringReader(large), large.length))
    }

    @Test fun boundedReadStopsAtFirstExcessCharacter() {
        val input = java.io.StringReader("abcdef")
        assertTrue(runCatching { ClashRequestPolicy.readBounded(input, 3) }
            .exceptionOrNull() is IllegalStateException)
        assertEquals('e'.code, input.read())
    }

    @Test fun boundedReadChecksCancellationBeforeReading() {
        val input = java.io.StringReader("abcd")
        assertTrue(runCatching {
            ClashRequestPolicy.readBounded(input, 4) { throw java.util.concurrent.CancellationException() }
        }.exceptionOrNull() is java.util.concurrent.CancellationException)
        assertEquals('a'.code, input.read())
    }

    @Test fun onlyDelayReadsUseProbeLane() {
        assertTrue(ClashRequestPolicy.isProbe("proxies/name/delay?timeout=5000", "GET"))
        assertTrue(ClashRequestPolicy.isProbe("group/proxy/delay?timeout=10000", "GET"))
        assertFalse(ClashRequestPolicy.isProbe("proxies", "GET"))
        assertFalse(ClashRequestPolicy.isProbe("connections", "GET"))
        assertFalse(ClashRequestPolicy.isProbe("rules", "GET"))
        assertFalse(ClashRequestPolicy.isProbe("proxies/delay", "PUT"))
        assertFalse(ClashRequestPolicy.isProbe("proxies?url=/delay", "GET"))
    }
}
