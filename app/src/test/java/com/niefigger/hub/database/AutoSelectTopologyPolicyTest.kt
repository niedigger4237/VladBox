package com.niefigger.hub.database

import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinition
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinitionTest
import org.junit.Assert.*
import org.junit.Test

class AutoSelectTopologyPolicyTest {
    private fun auto() = ProxyEntity(id = 1, groupId = 7).putBean(
        XrayAutoSelectDefinition.prepare(XrayAutoSelectDefinitionTest().fixture()).single())
    private fun chain(id: Long, vararg children: Long) = ProxyEntity(id = id, groupId = 7).putBean(
        ChainBean().apply { name = "fixture"; proxies = children.toList(); initializeDefaultValues() })

    @Test fun directAndNestedDependenciesAreRejected() {
        val a = auto()
        val inner = chain(2, 1, 1)
        val outer = chain(3, 2, 2)
        val rows = listOf(a, inner, outer).associateBy { it.id }
        assertTrue(AutoSelectTopologyPolicy.containsAutoSelect(listOf(3), rows::get))
        assertThrows(AutoSelectTopologyConflict::class.java) {
            AutoSelectTopologyPolicy.requireChain(outer.requireBean(), rows::get)
        }
        assertThrows(AutoSelectTopologyConflict::class.java) {
            AutoSelectTopologyPolicy.requireGroup(ProxyGroup(id = 8, frontProxy = 3), emptyList(), rows::get)
        }
        assertThrows(AutoSelectTopologyConflict::class.java) {
            AutoSelectTopologyPolicy.requireGroup(ProxyGroup(id = 7, landingProxy = 99),
                listOf(a.requireBean()), rows::get)
        }
    }

    @Test fun standaloneGroupAndSelectorStayAllowed() {
        val a = auto()
        for (selector in listOf(false, true)) {
            val group = ProxyGroup(id = 7, isSelector = selector)
            AutoSelectTopologyPolicy.requireGroup(group, listOf(a.requireBean())) { null }
            BackupProfileGraph.validate(listOf(a), listOf(group))
        }
    }

    @Test fun backupRejectsNestedAutoSelectEvenWithValidIds() {
        val a = auto()
        val inner = chain(2, 1, 1)
        val outer = chain(3, 2, 2)
        assertThrows(AutoSelectTopologyConflict::class.java) {
            BackupProfileGraph.validate(listOf(outer, inner, a), listOf(ProxyGroup(id = 7)))
        }
    }

    @Test fun repeatedAndCyclicReferencesDoNotExpandIndefinitely() {
        val first = chain(2, 3, 3)
        val second = chain(3, 2, 2)
        val rows = listOf(first, second).associateBy { it.id }
        assertFalse(AutoSelectTopologyPolicy.containsAutoSelect(listOf(2), rows::get))
    }
}
