package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test

class SelectorRoutingPolicyTest {
    @Test fun singleHopMembersNeverShareLogicalEntry() {
        assertFalse(SelectorRoutingPolicy.shareIngress(true, 0, 0))
        assertTrue(SelectorRoutingPolicy.shareIngress(true, 2, 2))
        assertFalse(SelectorRoutingPolicy.shareIngress(true, 0, 2))
        assertTrue(SelectorRoutingPolicy.shareIngress(false, 0, 0))
    }

    @Test fun explicitRoutesRemainPinnedAfterSelection() {
        val tags = mapOf(1L to "A", 2L to "B")
        assertEquals("A", SelectorRoutingPolicy.explicitRouteTag(true, 1, 1, tags))
        assertEquals("A", SelectorRoutingPolicy.explicitRouteTag(true, 2, 1, tags))
        assertEquals("B", SelectorRoutingPolicy.explicitRouteTag(true, 1, 2, tags))
        assertEquals("", SelectorRoutingPolicy.explicitRouteTag(true, 1, 3, tags))
        assertEquals("proxy", SelectorRoutingPolicy.explicitRouteTag(false, 1, 1, tags))
    }

    @Test fun changedWholeConfigOverrideRequiresRestart() {
        assertTrue(SelectorRoutingPolicy.sameConfigOverride(null, " "))
        assertTrue(SelectorRoutingPolicy.sameConfigOverride("{}", " {} "))
        assertFalse(SelectorRoutingPolicy.sameConfigOverride("{}", "{\"dns\":{}}"))
    }

    @Test fun refreshRebuildsOnlySelectorMembershipOrActualRuntimeDependencies() {
        fun affected(selector: Long, groups: Set<Long>, ids: Set<Long>, ready: Boolean = true) =
            SelectorRoutingPolicy.subscriptionAffected(ready, 10L, selector,
                setOf(10L, 20L), setOf(10L, 11L), groups, ids)

        assertFalse(affected(-1L, setOf(3L), emptySet())) // ordinary reorder
        assertFalse(affected(-1L, setOf(3L), setOf(99L))) // unrelated sibling
        assertTrue(affected(-1L, setOf(3L), setOf(10L))) // active profile changed
        assertTrue(affected(-1L, setOf(4L), setOf(20L))) // used chain or route hop
        assertTrue(affected(3L, setOf(3L), emptySet())) // selector order
        assertTrue(affected(3L, setOf(3L), setOf(99L))) // selector member added
        assertTrue(affected(3L, setOf(4L), setOf(11L))) // known selector member
        assertFalse(affected(3L, setOf(4L), setOf(99L))) // unrelated subscription
        assertTrue(affected(-1L, setOf(4L), setOf(99L), ready = false))
        assertFalse(affected(-1L, emptySet(), emptySet(), ready = false))
    }
}
