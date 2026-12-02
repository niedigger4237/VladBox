package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRefreshPolicyTest {
    private fun profile(name: String, uuid: String = "a", host: String = "example.org", vless: Boolean = true) =
        VMessBean().apply {
            this.name = name; this.uuid = uuid; serverAddress = host; serverPort = 443
            alterId = if (vless) -1 else 0
            initializeDefaultValues()
        }

    private fun old(id: Long, bean: VMessBean) = ProxyEntity(id = id, tx = 123, rx = 456).putBean(bean)

    @Test fun renameAndReorderKeepIdsAndLocalOverrides() {
        val a = old(10, profile("Old A").apply { customOutboundJson = """{"tag":"local"}""" })
        val b = old(20, profile("B", "b"))
        val incoming = listOf(profile("B", "b"), profile("New A"))
        val plan = SubscriptionRefreshPolicy.match(listOf(a, b), incoming)
        assertEquals(listOf(20L, 10L), plan.entries.map { it.previous?.id })
        assertTrue(plan.removed.isEmpty())
        SubscriptionRefreshPolicy.preserveLocalOptions(a.requireBean(), incoming[1])
        assertEquals(a.requireBean().customOutboundJson, incoming[1].customOutboundJson)
        assertEquals("New A", incoming[1].name)
        assertEquals(123L, plan.entries[1].previous!!.tx)
    }

    @Test fun deduplicationDoesNotDropDifferentCredentialsOrTransport() {
        val sources = listOf(profile("A"), profile("B", "b"), profile("C").apply {
            type = "ws"; path = "/proxy"
        }, profile("Duplicate"))
        val prepared = SubscriptionRefreshPolicy.prepare(sources, true)
        assertEquals(listOf("A", "B", "C"), prepared.beans.map { it.name })
        assertEquals(listOf("Duplicate"), prepared.duplicates)
    }

    @Test fun duplicateNamesNeverStealExplicitSuffix() {
        val prepared = SubscriptionRefreshPolicy.prepare(listOf(profile("A"), profile("A", "b"), profile("A (1)", "c")), false)
        assertEquals(listOf("A", "A (2)", "A (1)"), prepared.beans.map { it.name })
    }

    @Test fun exactIdentityWinsOverSwappedNames() {
        val a = old(1, profile("A"))
        val b = old(2, profile("B", "b"))
        val plan = SubscriptionRefreshPolicy.match(listOf(a, b), listOf(profile("B"), profile("A", "b")))
        assertEquals(listOf(1L, 2L), plan.entries.map { it.previous?.id })
    }

    @Test fun stableNameAllowsRotationButNotProtocolChange() {
        val a = old(1, profile("A"))
        val rotated = SubscriptionRefreshPolicy.match(listOf(a), listOf(profile("A", "new", "new.example.org")))
        assertEquals(1L, rotated.entries.single().previous!!.id)
        val changed = SubscriptionRefreshPolicy.match(listOf(a), listOf(profile("A", vless = false)))
        assertNull(changed.entries.single().previous)
        assertEquals(listOf(1L), changed.removed.map { it.id })
    }

    @Test fun ambiguousRenamesAreNotGuessed() {
        val old = listOf(old(1, profile("A")), old(2, profile("B")))
        val plan = SubscriptionRefreshPolicy.match(old, listOf(profile("C"), profile("D")))
        assertTrue(plan.entries.all { it.previous == null })
        assertEquals(listOf(1L, 2L), plan.removed.map { it.id })
    }

    @Test fun naiveMemoryPresetSurvivesRename() {
        fun bean(name: String, preset: String) = NaiveBean().apply {
            this.name = name; serverAddress = "example.org"; serverPort = 443
            username = "user"; password = "pass"; memoryProfile = preset
            initializeDefaultValues()
        }
        val old = ProxyEntity(id = 5).putBean(bean("Old", "low"))
        val incoming = bean("New", "automatic")
        val plan = SubscriptionRefreshPolicy.match(listOf(old), listOf(incoming))
        assertEquals(5L, plan.entries.single().previous!!.id)
        SubscriptionRefreshPolicy.preserveLocalOptions(old.requireBean(), incoming)
        assertEquals("low", incoming.memoryProfile)
    }
    @Test fun largeDuplicateNameGroupRetainsReservedNamesAndStableOrder() {
        val sources = (1..2000).map { profile("Same", uuid = "id-$it") } +
            listOf(profile("Same (1)", "reserved-1"), profile("Same (1000)", "reserved-1000"))
        val prepared = SubscriptionRefreshPolicy.prepare(sources, false)
        val names = prepared.beans.map { it.name }
        assertEquals(2002, names.distinct().size)
        assertEquals("Same", names[0])
        assertEquals("Same (2)", names[1])
        assertEquals("Same (2001)", names[1999])
        assertEquals(listOf("Same (1)", "Same (1000)"), names.takeLast(2))
    }

    @Test fun rotatedDuplicateNamesDoNotTransferIdsByGeneratedSuffix() {
        val previous = SubscriptionRefreshPolicy.prepare(
            listOf(profile("A", "first"), profile("A", "second")), false).beans
            .mapIndexed { index, bean -> ProxyEntity(id = index + 1L).putBean(bean) }
        val next = SubscriptionRefreshPolicy.prepare(
            listOf(profile("A", "new-second"), profile("A", "new-first")), false).beans
        val plan = SubscriptionRefreshPolicy.match(previous, next)
        assertTrue(plan.entries.all { it.previous == null })
        assertEquals(listOf(1L, 2L), plan.removed.map { it.id })
    }

    @Test fun exactIdentityStillWinsWhenDuplicateNamesReorder() {
        val previous = SubscriptionRefreshPolicy.prepare(
            listOf(profile("A", "first"), profile("A", "second")), false).beans
            .mapIndexed { index, bean -> ProxyEntity(id = index + 1L).putBean(bean) }
        val next = SubscriptionRefreshPolicy.prepare(
            listOf(profile("A", "second"), profile("A", "first")), false).beans
        val plan = SubscriptionRefreshPolicy.match(previous, next)
        assertEquals(listOf(2L, 1L), plan.entries.map { it.previous?.id })
        assertTrue(plan.removed.isEmpty())
    }

    @Test fun renameKeepsLatencyButConnectionRotationClearsOnlyTestResult() {
        val entity = old(42, profile("Old").apply { customConfigJson = """{"local":true}""" })
        entity.uuid = "stable"
        entity.status = 1
        entity.ping = 123
        entity.error = "old result"
        val renamed = profile("New")
        assertTrue(SubscriptionRefreshPolicy.applyMatchedUpdate(entity, renamed))
        assertEquals(1, entity.status)
        assertEquals(123, entity.ping)
        assertEquals("old result", entity.error)
        assertFalse(SubscriptionRefreshPolicy.applyMatchedUpdate(entity, profile("New")))
        val rotated = profile("New", "rotated", "new.example.org")
        assertTrue(SubscriptionRefreshPolicy.applyMatchedUpdate(entity, rotated))
        assertEquals(0, entity.status)
        assertEquals(0, entity.ping)
        assertNull(entity.error)
        assertEquals(42L, entity.id)
        assertEquals("stable", entity.uuid)
        assertEquals(123L, entity.tx)
        assertEquals(456L, entity.rx)
        assertEquals("""{"local":true}""", entity.requireBean().customConfigJson)
    }
}
