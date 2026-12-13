package com.niefigger.hub.ui.profile

import com.niefigger.hub.GroupType
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.v2ray.VMessBean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class AutoSelectEditorTest {
    private val group = ProxyGroup(id = 8, type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean())
    private fun key(i: Int) = UUID(7, i.toLong())
    private val rows = (1..27).map { i ->
        ProxyEntity(id = i.toLong(), groupId = 8, uuid = key(i).toString()).putBean(VMessBean().apply {
            name = "Node $i"
            serverAddress = when (i) { 1 -> "127.0.0.1"; 2 -> "::1"; else -> "node$i.invalid" }
            serverPort = 443
            uuid = "00000000-0000-4000-8000-000000000001"
            alterId = -1
            initializeDefaultValues()
        })
    }
    private val snapshot = UserSelectionSnapshot(group, rows)
    private val blank = UserAutoSelect(UserPolicy(UserStrategy.random), emptyList())
    private fun draft() = AutoSelectDraft(SelectionForm(0, null, "", null, emptyList(), emptyList(),
        null, 8, snapshot.choices().map { SelectionLine(it.id, "Node", "VLESS", it, null, it.uuid) }))

    @Test fun observerDefaultsAndSpecificSaveIssues() {
        val d = draft()
        assertEquals(SelectionImport().policy().strategy, d.strategy)
        assertEquals("https://www.gstatic.com/generate_204", d.url)
        assertEquals("3m", d.interval)
        assertEquals("3s", d.timeout)
        assertEquals("4", d.parallel)
        assertTrue(d.concurrent)
        assertEquals(DraftIssue.DESTINATION, d.issue())
        d.destination = 11L
        assertEquals(DraftIssue.MEMBERS, d.issue())
        d.toggle(key(3), true)
        assertNull(d.issue())
        d.parallel = "33"
        assertEquals(DraftIssue.PARALLEL, d.issue())
        d.parallel = "4"
        d.timeout = "wrong"
        assertEquals(DraftIssue.OBSERVER, d.issue())
        d.timeout = "3s"
        d.monitor = UserMonitor.BURST
        d.connectivity = "https://control.invalid"
        assertEquals(DraftIssue.CONTROL, d.issue())
        d.control = key(3)
        d.sampling = "0"
        assertEquals(DraftIssue.SAMPLES, d.issue())
        d.sampling = "1"
        d.strategy = UserStrategy.leastLoad
        d.tolerance = "2"
        assertEquals(DraftIssue.LOAD, d.issue())
        d.name = " "
        assertEquals(DraftIssue.NAME, d.issue())
    }

    @Test fun manualDomainChoicesRemainPrivateUntilCommit() {
        val d = draft()
        assertEquals(25, d.candidates.size)
        assertFalse(d.automatic)
        assertTrue(d.candidates.values.none { it.automatic })
        d.candidates.keys.forEach { d.toggle(it, true) }
        assertEquals(25, d.edits.size)
        assertTrue(draft().edits.isEmpty())
        d.toggle(key(4), false)
        val model = snapshot.commitChoices(blank, d.edits.values.toList(), d.policy())
        assertEquals(24, model.members.size)
        assertFalse(model.members.any { it.uuid in setOf(key(1), key(2), key(4)) })
    }

    @Test fun allStrategiesAndObserverFieldsUseExistingValidation() {
        val d = draft()
        d.toggle(key(3), true)
        d.url = "https://probe.invalid/check"
        d.interval = "8h"
        d.timeout = "3s"
        d.parallel = "2"
        d.concurrent = true
        d.sampling = "1"
        d.method = "HEAD"
        d.connectivity = "https://control.invalid/check"
        d.control = key(3)
        d.maxRtt = "3s"
        d.baselines = "1s, 3s"
        d.expected = "1"
        d.tolerance = "0.5"
        d.costs.add(SelectionCost(key(3), "", false, "1.5"))
        d.costs.add(SelectionCost(null, "^.*$", true, "2"))
        for (strategy in UserStrategy.values()) for (monitor in UserMonitor.values()) {
            d.strategy = strategy
            d.monitor = monitor
            val policy = d.policy()
            if (monitor == UserMonitor.NONE && strategy in listOf(UserStrategy.leastPing, UserStrategy.leastLoad)) {
                assertThrows(IllegalArgumentException::class.java) { policy.validate(setOf(key(3).toString())) }
                continue
            }
            val model = snapshot.commitChoices(blank, d.edits.values.toList(), policy)
            assertEquals(model, UserAutoSelect.decode(model.encode()))
            assertEquals(if (monitor == UserMonitor.BURST) key(3).toString() else null, model.validate())
            if (strategy == UserStrategy.leastLoad)
                assertEquals(2, JSONObject(policy.loadSettings).getJSONArray("costs").length())
        }
    }

    @Test fun invalidObserverOrMissingControlCannotSave() {
        val d = draft()
        d.monitor = UserMonitor.BURST
        d.interval = "9s"
        d.toggle(key(3), true)
        fun commit() = snapshot.commitChoices(blank, d.edits.values.toList(), d.policy())
        assertThrows(IllegalArgumentException::class.java) { commit() }
        d.interval = "8h"
        d.connectivity = "https://check.invalid"
        assertThrows(IllegalArgumentException::class.java) { commit() }
        d.control = key(4)
        assertThrows(IllegalArgumentException::class.java) { commit() }
        d.control = key(3)
        assertNotNull(commit())
    }

    @Test fun staleConfirmationCannotChangePolicyOrMembership() {
        val prior = snapshot.select(blank.policy, listOf(key(3), key(4)))
        rows[2].vmessBean!!.serverAddress = "rotated.invalid"
        val next = UserSelectionSnapshot(group, rows)
        val confirm = SelectionEdit.Confirm(next.choices().single { it.id == 3L })
        val edits = listOf(confirm, SelectionEdit.Exclude(key(4)))
        val changed = blank.policy.copy(includeNew = true)
        val committed = next.commitChoices(prior, edits, changed)
        assertTrue(committed.policy.includeNew)
        assertEquals(UserMemberState.EXCLUDED, next.resolve(committed).states[key(4)])
        rows[2].vmessBean!!.serverAddress = "changed-again.invalid"
        assertThrows(SelectionConflict::class.java) {
            UserSelectionSnapshot(group, rows).commitChoices(prior, edits, changed)
        }
        assertFalse(prior.policy.includeNew)
        assertEquals(UserChoice.MANUAL, prior.members.last().choice)
    }

    @Test fun labelAndProfileIdentity() {
        val label = safeSelectionLabel("server 00000000-0000-4000-8000-000000000001 token=private https://test.invalid/key")
        assertFalse(label.contains("0000") || label.contains("private") || label.contains("test.invalid"))
        val entity = ProxyEntity(id = 45, type = ProxyEntity.TYPE_USER_AUTO_SELECT,
            uuid = key(45).toString(), selectionName = "My group")
        assertEquals("My group", entity.displayName())
        assertFalse(entity.haveLink())
        assertThrows(IllegalArgumentException::class.java) { BackupImportPlan.validateRuntimeAdmission(listOf(entity)) }
    }
}
