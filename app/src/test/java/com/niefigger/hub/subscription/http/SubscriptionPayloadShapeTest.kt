package com.niefigger.hub.subscription.http

import com.niefigger.hub.util.encoding.Base64Codec
import org.junit.Assert.*
import org.junit.Test

class SubscriptionPayloadShapeTest {
    private val links = "vless://fixture@127.0.0.1:443#private-name\ntrojan://secret@example.org:443"
    private val json = """[{"inbounds":[],"outbounds":[{"protocol":"vless"}],
        "routing":{"balancers":[{"strategy":{"type":"leastPing"}},{"strategy":{"type":"random"}}]},
        "observatory":{},"burstObservatory":{}},{"outbounds":[{"protocol":"trojan"}]}]"""

    @Test fun plainAndEncodedLinks() {
        assertEquals("links", SubscriptionPayloadShape.inspect(links).format)
        val result = SubscriptionPayloadShape.inspect(Base64Codec.encode(links.toByteArray()))
        assertEquals("base64-links", result.format)
        assertEquals(2, result.links)
        assertFalse(result.summary().contains("private-name"))
        assertFalse(result.summary().contains("fixture"))
    }

    @Test fun jsonAndEncodedJsonHaveSameCounts() {
        val shape = SubscriptionPayloadShape.inspect(json)
        assertEquals("json", shape.format)
        assertEquals(1, shape.fullXray)
        assertEquals(2, shape.outbounds)
        assertEquals(2, shape.balancers)
        assertEquals(1, shape.leastPing)
        assertEquals(1, shape.random)
        assertEquals(1, shape.observatory)
        assertEquals(1, shape.burstObservatory)
        assertEquals(shape.copy(format = "base64-json"),
            SubscriptionPayloadShape.inspect(Base64Codec.encode(json.toByteArray())))
    }

    @Test fun explicitTopologyIsCountedWithoutLoggingTags() {
        val shape = SubscriptionPayloadShape.inspect("""{"outbounds":[
            {"tag":"private-a","protocol":"vless"},{"tag":"private-b","protocol":"vless"}],
            "routing":{"balancers":[{"tag":"private-group","selector":["private-"],"strategy":{"type":"leastPing"}}],
            "rules":[{"type":"field","network":"tcp,udp","balancerTag":"private-group"}]},
            "observatory":{"subjectSelector":["private-"]}}""")
        assertEquals(1, shape.resolvedLeastPing)
        assertEquals(2, shape.resolvedMembers)
        assertEquals(0, shape.unresolvedBalancerConfigs)
        assertFalse(shape.summary().contains("private-"))
    }

    @Test fun limitsAndMalformedInputAreDiagnosticOnly() {
        assertEquals("oversize", SubscriptionPayloadShape.inspect("a".repeat(262145)).format)
        assertEquals("json-uninspected", SubscriptionPayloadShape.inspect("[".repeat(49) + "]".repeat(49)).format)
        assertEquals("invalid-json", SubscriptionPayloadShape.inspect("{} trailing").format)
        assertEquals("unknown", SubscriptionPayloadShape.inspect("fixture-token!").format)
    }

    @Test fun loopbackIsLiteralNotDomainGuess() {
        for (host in listOf("127.0.0.1", "127.1.2.3", "::1", "[::1]", "localhost"))
            assertTrue(SubscriptionPayloadShape.isLoopback(host))
        for (host in listOf("127.0.0.1.example.org", "127.0.0.999", "0.0.0.0", "example.org"))
            assertFalse(SubscriptionPayloadShape.isLoopback(host))
    }
}
