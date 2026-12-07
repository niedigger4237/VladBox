package com.niefigger.hub.fmt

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

    @Test fun namesRemainUniqueAndKeepOriginalSuffixOrder() {
        val names = mutableListOf<String>()
        val reserved = setOf("proxy", "direct", "bypass", "block")
        val inputs = listOf("A", "A", "A-1", "A", "A-2", "A")
        assertEquals(listOf("A", "A-1", "A-1-1", "A-2", "A-2-1", "A-3"),
            inputs.map { SelectorRoutingPolicy.allocateName(it, names, reserved) })
        assertEquals(6, names.toSet().size)
    }

    @Test fun reservedAndGeneratedTagsCannotBecomeSelectorEntryNames() {
        val names = mutableListOf<String>()
        val reserved = setOf("proxy", "direct", "bypass", "block")
        val inputs = listOf("proxy", "direct", "bypass", "block", "g-42", "c-1-2-3", "g-42")
        assertEquals(listOf("proxy-1", "direct-1", "bypass-1", "block-1",
            "g-42-1", "c-1-2-3-1", "g-42-2"),
            inputs.map { SelectorRoutingPolicy.allocateName(it, names, reserved) })
    }

    @Test fun namesAreNotNormalizedAndAllocationIsLocalToEachBuild() {
        val reserved = setOf("proxy", "direct", "bypass", "block")
        val inputs = listOf("Proxy", " proxy ", "", "", "g-1-extra", "c-1-2")
        val expected = listOf("Proxy", " proxy ", "", "-1", "g-1-extra", "c-1-2")
        repeat(2) {
            val names = mutableListOf<String>()
            assertEquals(expected, inputs.map { SelectorRoutingPolicy.allocateName(it, names, reserved) })
            assertEquals(expected, names)
        }
    }

    @Test fun hopTagPrecedenceAndIngressSharingMatchOriginalTopology() {
        for (selector in listOf(false, true)) {
            for (chainId in listOf(0L, 7L)) {
                for (lastIndex in 0..3) {
                    for (index in 0..lastIndex) {
                        val profileId = 42L
                        var expected = "c-$chainId-$index-$profileId"
                        var shared = false
                        if (index == lastIndex) {
                            shared = !selector || index != 0
                            expected = "g-$profileId"
                        }
                        if (chainId == 0L && index == 0) expected = "proxy"
                        if (selector && index == 0) expected = "member"
                        var nameCalls = 0
                        val actual = SelectorRoutingPolicy.proposedHopTag(
                            chainId, index, lastIndex, profileId, selector
                        ) { nameCalls++; "member" }
                        assertEquals(expected, actual)
                        assertEquals(shared, SelectorRoutingPolicy.shareIngress(selector, index, lastIndex))
                        assertEquals(if (selector && index == 0) 1 else 0, nameCalls)
                    }
                }
            }
        }
    }

    @Test fun repeatedPhysicalProfileKeepsLogicalSelectorEntriesAndSharedIngress() {
        val names = mutableListOf<String>()
        val reserved = setOf("proxy", "direct", "bypass", "block")
        fun tag(chainId: Long, index: Int, lastIndex: Int) =
            SelectorRoutingPolicy.proposedHopTag(chainId, index, lastIndex, 42L, true) {
                SelectorRoutingPolicy.allocateName("same", names, reserved)
            }
        assertEquals("same", tag(1, 0, 0))
        assertEquals("same-1", tag(2, 0, 0))
        assertFalse(SelectorRoutingPolicy.shareIngress(true, 0, 0))
        assertEquals("same-2", tag(3, 0, 2))
        assertEquals("c-3-1-42", tag(3, 1, 2))
        assertEquals("g-42", tag(3, 2, 2))
        assertEquals("g-42", tag(4, 1, 1))
        assertTrue(SelectorRoutingPolicy.shareIngress(true, 2, 2))
        assertTrue(SelectorRoutingPolicy.shareIngress(true, 1, 1))
        assertEquals(listOf("same", "same-1", "same-2"), names)
    }
}
