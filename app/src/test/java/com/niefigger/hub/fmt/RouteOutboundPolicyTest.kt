package com.niefigger.hub.fmt

import com.niefigger.hub.config.dns.DnsRoutingPolicy
import org.junit.Assert.*
import org.junit.Test

class RouteOutboundPolicyTest {
    @Test fun builtinActionsKeepExistingTags() {
        for (selector in listOf(false, true)) {
            assertEquals(TAG_PROXY, RouteOutboundPolicy.resolve(0, selector, 10, emptyMap()))
            assertEquals(TAG_BYPASS, RouteOutboundPolicy.resolve(-1, selector, 10, emptyMap()))
            assertEquals(TAG_BLOCK, RouteOutboundPolicy.resolve(-2, selector, 10, emptyMap()))
        }
        assertEquals(RouteOutboundPolicy.Action(null, "reject"), RouteOutboundPolicy.action(TAG_BLOCK))
        assertEquals(RouteOutboundPolicy.Action(TAG_PROXY, null), RouteOutboundPolicy.action(TAG_PROXY))
        assertEquals(RouteOutboundPolicy.Action(TAG_BYPASS, null), RouteOutboundPolicy.action(TAG_BYPASS))
    }

    @Test fun concreteMembersAndChainEntriesStayPinned() {
        val tags = mapOf(10L to "member-A", 20L to "member-B", 30L to "c-30-0-31", 40L to "g-40")
        for (main in listOf(10L, 20L)) {
            assertEquals("member-A", RouteOutboundPolicy.resolve(10, true, main, tags))
            assertEquals("member-B", RouteOutboundPolicy.resolve(20, true, main, tags))
            assertEquals("c-30-0-31", RouteOutboundPolicy.resolve(30, true, main, tags))
            assertEquals("g-40", RouteOutboundPolicy.resolve(40, true, main, tags))
        }
        assertEquals(TAG_PROXY, RouteOutboundPolicy.resolve(10, false, 10, emptyMap()))
        assertEquals("c-30-0-31", RouteOutboundPolicy.resolve(30, false, 10, tags))
        // A non-selector can share the physical single-hop proxy tag.
        assertEquals(TAG_PROXY, RouteOutboundPolicy.resolve(40, false, 10, mapOf(40L to TAG_PROXY)))
    }

    @Test fun missingOrInvalidActionsNeverFallThrough() {
        for (id in listOf(-3L, Long.MIN_VALUE, 99L)) {
            assertTrue(runCatching { RouteOutboundPolicy.resolve(id, true, 10, emptyMap()) }.isFailure)
            assertTrue(runCatching { RouteOutboundPolicy.validateId(id) { false } }.isFailure)
        }
        for (tag in listOf("", " ", TAG_PROXY, TAG_DIRECT, TAG_BYPASS, TAG_BLOCK)) {
            assertTrue(tag, runCatching {
                RouteOutboundPolicy.resolve(20, true, 10, mapOf(20L to tag))
            }.isFailure)
        }
        RouteOutboundPolicy.validateId(20) { it == 20L }
        RouteOutboundPolicy.validateId(-2) { error("Built-in action has no profile lookup") }
    }

    @Test fun compiledRejectAndPinnedDnsUseCorrectActions() {
        val pinned = RouteOutboundPolicy.resolve(20, true, 10, mapOf(20L to "member-B"))
        val dns = DnsRoutingPolicy.resolve("remote", false, false)
        assertEquals("dns-remote", dns.automaticTarget(20, pinned))
        assertEquals("dns-direct", dns.automaticTarget(-1, TAG_BYPASS))
        assertEquals("block", dns.automaticTarget(-2, TAG_BLOCK))
        val plan = RouteOutboundPolicy.action(TAG_BLOCK)
        val options = com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions().apply {
            domain_suffix = listOf("example.org")
            outbound = plan.outbound
            action = plan.action
        }.asMap()
        assertEquals("reject", options["action"])
        assertFalse(options.containsKey("outbound"))
    }
}
