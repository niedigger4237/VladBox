package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.SelectorRoutingPolicy
import org.junit.Assert.*
import org.junit.Test

class SubscriptionDependencyPolicyTest {
    private fun leaf(id: Long) = ProxyEntity(id = id).putBean(VMessBean().apply {
        name = "Server $id"; serverAddress = "example.org"; serverPort = 443
        initializeDefaultValues()
    })
    private fun chain(id: Long, vararg ids: Long) = ProxyEntity(id = id).putBean(ChainBean().apply {
        name = "Chain $id"; proxies = ids.toList(); initializeDefaultValues()
    })

    @Test fun protectsNestedChainsAcrossGroups() {
        val removed = leaf(10)
        val inner = chain(20, 10, 11)
        val outer = chain(30, 20, 12)
        val conflicts = SubscriptionDependencyPolicy.conflicts(listOf(removed),
            listOf(removed, inner, outer), emptyList(), emptyList())
        assertEquals(listOf("Server 10 -> Proxy Chain: Chain 20"), conflicts)
    }

    @Test fun protectsBothGroupHopsAndInactiveRules() {
        val removed = leaf(10)
        val group = ProxyGroup(id = 2, name = "Fixture", frontProxy = 10, landingProxy = 10)
        val rules = listOf("Active" to RuleEntity(name = "Apps", outbound = 10),
            "Inactive" to RuleEntity(name = "Pinned", outbound = 10),
            "Active" to RuleEntity(name = "Direct", outbound = -1))
        val conflicts = SubscriptionDependencyPolicy.conflicts(listOf(removed), listOf(removed), listOf(group), rules)
        assertEquals(4, conflicts.size)
        assertTrue(conflicts.any { it.contains("Inactive / Pinned") })
    }

    @Test fun unrelatedRemovalAllowed() {
        val removed = leaf(10)
        assertTrue(SubscriptionDependencyPolicy.conflicts(listOf(removed), listOf(chain(20, 11, 12)),
            listOf(ProxyGroup(frontProxy = 11)), listOf("Active" to RuleEntity(outbound = 12))).isEmpty())
    }

    @Test fun ordinaryChainAndPinnedOutboundChangesRebuildButUnrelatedDoNot() {
        fun affected(groups: Set<Long>, ids: Set<Long>) = SelectorRoutingPolicy.configurationAffected(
            30, 3, -1, setOf(10, 11, 30), setOf(3, 5), emptySet(), groups, ids)
        assertTrue(affected(setOf(8), setOf(10)))
        assertTrue(affected(setOf(3), emptySet()))
        assertTrue(affected(setOf(5), emptySet()))
        assertTrue(affected(setOf(3), setOf(30)))
        assertFalse(affected(setOf(3), setOf(99)))
    }

    @Test fun selectorMembershipChangesRebuild() {
        assertTrue(SelectorRoutingPolicy.configurationAffected(30, 3, 3, setOf(10), setOf(3),
            setOf(30), setOf(3), setOf(40)))
        assertFalse(SelectorRoutingPolicy.configurationAffected(30, 3, 3, setOf(10), setOf(3),
            setOf(30), setOf(5), setOf(40)))
    }

    @Test fun deletingAGroupIgnoresOnlyDependenciesRemovedWithIt() {
        val removed = leaf(10)
        val internalChain = chain(20, 10, 11)
        val group = ProxyGroup(id = 2, name = "Removed group", frontProxy = 10)
        val otherGroup = ProxyGroup(id = 3, name = "Retained group", landingProxy = 10)
        val all = listOf(removed, internalChain)
        assertTrue(SubscriptionDependencyPolicy.conflicts(all, all, listOf(group), emptyList(),
            removedGroupIds = setOf(2L)).isEmpty())
        assertEquals(listOf("Server 10 -> Front Proxy: Removed group"),
            SubscriptionDependencyPolicy.conflicts(all, all, listOf(group), emptyList()))
        val conflicts = SubscriptionDependencyPolicy.conflicts(all, all, listOf(group, otherGroup),
            listOf("Inactive" to RuleEntity(name = "Disabled pinned", enabled = false, outbound = 20)),
            removedGroupIds = setOf(2L))
        assertTrue(conflicts.any { it.contains("Retained group") })
        assertTrue(conflicts.any { it.contains("Inactive / Disabled pinned") })
        assertEquals(2, conflicts.size)
    }

}
