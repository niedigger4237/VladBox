package com.niefigger.hub.database

import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport.ImportedChain
import org.junit.Assert.*
import org.junit.Test

class ImportedChainInsertionTest {
    private fun bean(name: String) = VMessBean().apply {
        this.name = name
        serverAddress = "example.org"
        serverPort = 443
        uuid = "00000000-0000-4000-8000-000000000001"
        alterId = -1
        initializeDefaultValues()
    }

    @Test fun equalMembersStayDistinctAndNestedChainsUseActualIds() {
        val a = bean("A")
        val b = bean("B")
        assertNotSame(a, b)
        assertEquals(a, b)
        val inner = ChainBean().apply { name = "Inner" }
        val insertion = ImportedChainInsertion()
        val actualIds = listOf(101L, 203L, 307L, 409L)
        val calls = mutableListOf<String>()
        var writes = 0
        insertion.insertAll(7, listOf(a, b),
            listOf(ImportedChain("Inner", listOf(a, b, a), inner),
                ImportedChain("Outer", listOf(inner, b))),
            readGroup = { calls.add("group"); assertEquals(7L, it); ProxyGroup(id = it) },
            nextOrder = { calls.add("order"); assertEquals(7L, it); if (writes == 0) null else writes + 1L },
            addProxy = {
                calls.add("insert")
                assertEquals(7L, it.groupId)
                assertEquals(0L, it.id)
                assertEquals(writes + 1L, it.userOrder)
                actualIds[writes++]
            })
        assertEquals(listOf("group", "order", "insert", "order", "insert",
            "order", "insert", "order", "insert"), calls)
        assertEquals(actualIds, insertion.created.map { it.id })
        assertSame(a, insertion.created[0].requireBean())
        assertSame(b, insertion.created[1].requireBean())
        assertEquals(listOf(101L, 203L, 101L), insertion.created[2].chainBean!!.proxies)
        assertEquals(listOf(307L, 203L), insertion.created[3].chainBean!!.proxies)
        assertEquals(listOf("A", "B", "Inner", "Outer"), insertion.created.map { it.displayName() })
    }

    @Test fun missingGroupRejectsBeforeInsertion() {
        val insertion = ImportedChainInsertion()
        val failure = runCatching {
            insertion.insertAll(7, listOf(bean("A")), emptyList(),
                { null }, { error("Unexpected order") }, { error("Unexpected insert") })
        }.exceptionOrNull()
        assertEquals("Import group not found", failure?.message)
        assertTrue(insertion.created.isEmpty())
    }

    @Test fun groupHopsBlockChainsButNotOrdinaryImportedMembers() {
        val a = bean("A")
        val b = bean("B")
        for (group in listOf(ProxyGroup(id = 7, frontProxy = 11), ProxyGroup(id = 7, landingProxy = 12))) {
            val insertion = ImportedChainInsertion()
            val failure = runCatching {
                insertion.insertAll(7, listOf(a, b), listOf(ImportedChain("Chain", listOf(a, b))),
                    { group }, { error("Unexpected order") }, { error("Unexpected insert") })
            }.exceptionOrNull()
            assertEquals("Import chains into a group without front or landing proxies", failure?.message)
            assertTrue(insertion.created.isEmpty())
            insertion.insertAll(7, listOf(a), emptyList(), { group }, { null }, { 101L })
            assertEquals(101L, insertion.created.single().id)
        }
    }

    @Test fun incompleteAndUnresolvedHopsPropagateWithoutInsertingChain() {
        val a = bean("A")
        val unresolved = bean("A")
        for ((hops, message) in listOf(
            listOf(a) to "Incomplete imported proxy chain",
            listOf(a, unresolved) to "Missing imported proxy hop")) {
            val insertion = ImportedChainInsertion()
            var writes = 0
            val failure = runCatching {
                insertion.insertAll(7, listOf(a), listOf(ImportedChain("Chain", hops)),
                    { ProxyGroup(id = 7) }, { null }, { writes++; 101L })
            }.exceptionOrNull()
            assertEquals(message, failure?.message)
            assertEquals(1, writes)
            assertEquals(101L, insertion.created.single().id)
        }
    }

    @Test fun writeFailureStopsBeforeRemainingMembers() {
        val insertion = ImportedChainInsertion()
        val failure = IllegalStateException("fixture insert failure")
        var writes = 0
        val actual = runCatching {
            insertion.insertAll(7, listOf(bean("A"), bean("B"), bean("C")), emptyList(),
                { ProxyGroup(id = 7) }, { null }, {
                    if (++writes == 2) throw failure
                    101L
                })
        }.exceptionOrNull()
        assertSame(failure, actual)
        assertEquals(2, writes)
        assertEquals(101L, insertion.created.single().id)
    }

    @Test fun autoSelectBatchIsValidatedBeforeFirstInsert() {
        val source = com.niefigger.hub.subscription.parse.XrayAutoSelectDefinitionTest().fixture()
        val auto = com.niefigger.hub.subscription.parse.XrayAutoSelectDefinition.prepare(source).single()
        val regular = bean("ordinary")
        var writes = 0L
        fun save(group: ProxyGroup, chains: List<ImportedChain> = emptyList()) =
            ImportedChainInsertion().also { insertion ->
                insertion.insertAll(7, listOf(regular, auto), chains, { group }, { null }, { ++writes })
            }
        val group = ProxyGroup(id = 7)
        assertThrows(AutoSelectTopologyConflict::class.java) { save(ProxyGroup(id = 7, frontProxy = 11)) }
        assertThrows(IllegalArgumentException::class.java) {
            save(group, listOf(ImportedChain("invalid", listOf(regular, auto))))
        }
        assertEquals(0L, writes)
        assertSame(auto, save(group).created.last().autoSelectBean)
        auto.definition = "{}"
        assertThrows(IllegalArgumentException::class.java) { save(group) }
        assertEquals(2L, writes)
    }

    @Test fun rawNativeOverridesCannotBeImportedAsOrdinaryProfiles() {
        val raw = """{"outbounds+":[{"type":"auto_select"}]}"""
        val candidates = listOf(
            bean("config").apply { customConfigJson = raw },
            bean("outbound").apply { customOutboundJson = """{"type":"auto_select"}""" },
            com.niefigger.hub.fmt.config.ConfigBean().apply { config = raw },
        )
        for (candidate in candidates) {
            assertThrows(IllegalArgumentException::class.java) {
                ImportedChainInsertion().insertAll(7, listOf(bean("first"), candidate), emptyList(),
                    { ProxyGroup(id = it) }, { null }, { error("Unexpected insert") })
            }
        }
    }
}
