package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.GroupType
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.v2ray.VMessBean
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SelectionRefreshTest {
    private val group = ProxyGroup(id = 8, type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean())
    private fun key(i: Int) = UUID(2, i.toLong())
    private fun leaf(i: Int, host: String = "node$i.invalid") =
        ProxyEntity(id = i.toLong(), groupId = group.id, uuid = key(i).toString()).putBean(VMessBean().apply {
            name = "node$i"
            serverAddress = host
            serverPort = 443
            uuid = "00000000-0000-4000-8000-000000000001"
            alterId = -1
            initializeDefaultValues()
        })
    private val policy = UserPolicy(UserStrategy.random, includeNew = true)
    private fun snapshot(rows: List<ProxyEntity>) = UserSelectionSnapshot(group, rows)

    @Test fun mixedRefreshPreservesOnlyVerifiedConnectionsPerOwner() {
        val old = (1..27).map { i -> leaf(i, when (i) {
            1 -> "127.0.0.1"
            2 -> "::1"
            3 -> "2606:4700:4700::1111"
            4 -> "8.8.4.4"
            else -> "node$i.invalid"
        }) }
        val before = snapshot(old)
        assertEquals(25, before.eligible().size)
        val stable = before.select(policy, listOf(key(3)), setOf(key(4)))
        val affected = before.select(policy, listOf(key(5), key(27)))
        val incoming = old.dropLast(1).reversed().map {
            it.requireBean().clone().apply {
                if (it.id == 3L) name = "renamed"
                if (it.id == 5L) (this as VMessBean).uuid = "00000000-0000-4000-8000-000000000002"
            }
        } + listOf(leaf(28, "9.9.9.9"), leaf(29, "2001:4860:4860::8888"), leaf(30),
            leaf(31, "127.0.0.2")).map { it.requireBean() }
        val plan = SubscriptionRefreshPolicy.match(old, incoming)
        val rows = old.associateBy { it.id }.toMutableMap()
        var id = 27
        val inserted = linkedSetOf<Long>()
        SubscriptionRefreshMutation().apply(group, plan, emptyList(), { row ->
            row.id = (++id).toLong()
            row.uuid = key(id).toString()
            rows[row.id] = row
            inserted.add(row.id)
            row.id
        }, { updates -> updates.forEach { rows[it.id] = it } },
            { removed -> removed.forEach { rows.remove(it.id) } }, { rows.size.toLong() })
        val after = snapshot(rows.values.toList())
        val next = after.additions(stable, inserted)
        assertEquals(listOf(3, 4, 28, 29).map(::key), next.members.map { it.uuid })
        assertEquals(UserMemberState.PRESENT, after.resolve(next).states[key(3)])
        assertEquals(UserMemberState.EXCLUDED, after.resolve(next).states[key(4)])
        assertEquals(affected, after.additions(affected, inserted))
        val state = after.resolve(affected)
        assertEquals(UserMemberState.CHANGED, state.states[key(5)])
        assertEquals(UserMemberState.MISSING, state.states[key(27)])
        assertTrue(state.empty)
        assertEquals(next, after.additions(next, inserted))
    }

    @Test fun missingExclusionAndDuplicateReturnsRequireExplicitMapping() {
        val prior = snapshot(listOf(leaf(1), leaf(2, "8.8.8.8"))).select(policy, listOf(key(1)), setOf(key(2)))
        val next = snapshot(listOf(leaf(1), leaf(3, "8.8.8.8"), leaf(4, "8.8.8.8")))
        assertEquals(prior, next.additions(prior, setOf(3L, 4L)))
        val target = next.choices().single { it.id == 4L }
        val mapped = next.applyEdit(prior, SelectionEdit.Replace(key(2), target))
        assertEquals(UserMemberState.EXCLUDED, next.resolve(mapped).states[key(4)])
        assertEquals(mapped, next.additions(mapped, setOf(3L, 4L)))
        assertEquals(prior.members.first(), mapped.members.first())
    }

    @Test fun candidateMustStillMatchAtCommit() {
        val original = snapshot(listOf(leaf(1))).select(policy, listOf(key(1)))
        val changed = snapshot(listOf(leaf(1, "first.invalid")))
        val candidate = changed.choices().single()
        val rotated = snapshot(listOf(leaf(1, "second.invalid")))
        assertThrows(IllegalArgumentException::class.java) {
            rotated.applyEdit(original, SelectionEdit.Confirm(candidate))
        }
        val accepted = changed.applyEdit(original, SelectionEdit.Confirm(candidate))
        assertFalse(changed.resolve(accepted).empty)
        val excluded = changed.applyEdit(accepted, SelectionEdit.Exclude(key(1)))
        assertTrue(changed.resolve(excluded).empty)
        val enabled = changed.applyEdit(excluded, SelectionEdit.Include(candidate))
        assertEquals(accepted, enabled)
        assertFalse(changed.applyEdit(enabled, SelectionEdit.IncludeNew(false)).policy.includeNew)
    }

    @Test fun ambiguousIdentityCannotBeConfirmedByPosition() {
        val model = snapshot(listOf(leaf(1))).select(policy, listOf(key(1)))
        val next = snapshot(listOf(leaf(1), leaf(2).copy(uuid = key(1).toString()), leaf(3)))
        assertEquals(UserMemberState.AMBIGUOUS, next.resolve(model).states[key(1)])
        val replacement = next.choices().single()
        val mapped = next.applyEdit(model, SelectionEdit.Replace(key(1), replacement))
        assertEquals(key(3), mapped.members.single().uuid)
        assertFalse(next.resolve(mapped).empty)
    }

    @Test fun validationCacheIsSessionScopedAndNeverCachesFailure() {
        val cache = SelectionValidation()
        var calls = 0
        fun checkStamp(id: Long, stamp: Int, actual: String) =
            cache.matches(id, "current", byteArrayOf(stamp.toByte())) { calls++; actual }
        repeat(100) { assertTrue(checkStamp(42, 1, "current")) }
        assertEquals(1, calls)
        assertTrue(checkStamp(43, 1, "current"))
        assertFalse(checkStamp(42, 2, "stale"))
        assertFalse(checkStamp(42, 2, "stale"))
        assertTrue(checkStamp(42, 1, "current"))
        assertEquals(5, calls)
    }
}
