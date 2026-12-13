package com.niefigger.hub.database

import com.niefigger.hub.GroupType
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.importing.ProfileFile
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinition
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinitionTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CancellationException

class SelectionBackupTest {
    private fun key(i: Int) = UUID(9, i.toLong())
    private val source = ProxyGroup(id = 8, type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean().apply {
        initializeDefaultValues()
        link = "https://fixture.invalid/sample"
    })
    private val group = ProxyGroup(id = 9, isSelector = true)
    private val groups = listOf(source, group)
    private val physical = (1..6).map { i ->
        ProxyEntity(id = i.toLong(), uuid = key(i).toString(), groupId = 8).putBean(VMessBean().apply {
            name = "label"
            serverAddress = "node$i.invalid"
            serverPort = 443
            uuid = "00000000-0000-4000-8000-000000000001"
            alterId = -1
            initializeDefaultValues()
        })
    }
    private val profile = ProxyEntity(id = 42, uuid = key(42).toString(), type = ProxyEntity.TYPE_USER_AUTO_SELECT,
        groupId = 9, selectionName = "Selection", userOrder = 5, rx = 1234, tx = 4321)
    private val policy = UserPolicy(UserStrategy.leastLoad, UserMonitor.BURST,
        """{"pingConfig":{"interval":"8h","timeout":"3s","sampling":1,"connectivity":"https://test.invalid",
            "connectivityOutbound":"${key(1)}"}}""",
        """{"expected":1,"maxRTT":"3s","costs":[{"match":"${key(2)}","value":2}]}""", true)
    private val model = UserSelectionSnapshot(source, physical)
        .select(policy, (1..5).map(::key), setOf(key(6)))
    private val owner = UserAutoSelectRow(1, profile.uuid, 8, 4, model.encode(), logicalId = 42)
    private fun saved(rows: List<ProxyEntity> = physical, row: UserAutoSelectRow = owner) =
        JSONArray(SelectionBackup.encode(rows + profile, groups, listOf(row)))
    private fun invalid(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }

    @Test fun twoOwnersProviderAndSelectorRoundTripWithoutCredentialCopies() {
        val provider = ProxyEntity(id = 75, groupId = 8).putBean(
            XrayAutoSelectDefinition.prepare(XrayAutoSelectDefinitionTest().fixture()).single())
        val all = physical + provider
        val other = profile.copy(id = 43, uuid = key(43).toString(), selectionName = "Second")
        val owners = listOf(owner, owner.copy(id = 2, uuid = other.uuid, logicalId = 43))
        val data = SelectionBackup.encode(all + profile + other, groups, owners)
        val payload = JSONObject().put("version", 2).put("profiles", JSONArray()).put("groups", JSONArray())
            .put(SelectionBackup.SECTION, JSONArray(data))
        BackupImportPlan.validateEnvelope(payload)
        val rows = all.map { KryoConverters.deserializeBackup(ProxyEntity(), KryoConverters.serialize(it)) }
        val restoredGroups = groups.map { KryoConverters.deserializeBackup(ProxyGroup(), KryoConverters.serialize(it)) }
        val restored = SelectionBackup.decode(JSONObject(payload.toString()).getJSONArray(SelectionBackup.SECTION),
            rows, restoredGroups)
        BackupImportPlan.validateRuntimeAdmission(rows)
        BackupProfileGraph.validate(rows + restored.logical, restoredGroups)
        assertTrue(restoredGroups.last().isSelector)
        assertEquals(listOf("Selection", "Second"), restored.logical.map { it.selectionName })
        assertEquals(1234L, restored.logical.first().rx)
        assertEquals(4321L, restored.logical.first().tx)
        assertEquals(owners.map { it.uuid }, restored.owners.map { it.uuid })
        restored.owners.forEach {
            assertEquals(model, UserAutoSelect.decode(it.definition))
            assertFalse(it.definition.toString(Charsets.ISO_8859_1).contains("node1.invalid"))
        }
    }

    @Test fun statesSurviveAndNoSourceCannotBindByNumber() {
        val rows = physical.filterNot { it.id == 2L } + physical[2].copy(id = 99)
        physical[3].vmessBean!!.serverAddress = "rotated.invalid"
        physical[4].vmessBean!!.serverAddress = "127.0.0.1"
        val data = saved(rows)
        val restored = SelectionBackup.decode(data, rows, groups)
        val state = UserSelectionSnapshot(source, rows).resolve(UserAutoSelect.decode(restored.owners.single().definition))
        assertEquals(listOf(UserMemberState.PRESENT, UserMemberState.MISSING, UserMemberState.AMBIGUOUS,
            UserMemberState.CHANGED, UserMemberState.UNSUPPORTED, UserMemberState.EXCLUDED),
            (1..6).map { state.states[key(it)] })
        val orphan = SelectionBackup.decode(data, emptyList(), listOf(group))
        assertNull(orphan.owners.single().sourceId)
        assertEquals(model, UserAutoSelect.decode(orphan.owners.single().definition))
        invalid { SelectionBackup.decode(data, rows, listOf(group, source.copy(subscription = SubscriptionBean()))) }
    }

    @Test fun explicitIdsRebindRulesAndSourceWithoutChangingMemberKeys() {
        val plan = BackupImportPlan(physical + profile, groups, listOf(RuleEntity(outbound = 42)),
            null, null, null, selections = listOf(owner))
        val target = plan.rekey((physical + profile).associate { it.id to it.id + 100 }, mapOf(8L to 18L, 9L to 19L))
        assertEquals(142L, target.legacyRules!!.single().outbound)
        assertEquals(142L, target.selections.single().logicalId)
        assertEquals(18L, target.selections.single().sourceId)
        assertEquals(19L, target.profiles!!.last().groupId)
        assertEquals(model, UserAutoSelect.decode(target.selections.single().definition))
        val partial = plan.copy(profiles = null, groups = null, selections = emptyList(), ruleIdentities = plan.profiles)
        assertEquals(142L, partial.bindRules(target.profiles!!).legacyRules!!.single().outbound)
        invalid { partial.bindRules(listOf(profile.copy(uuid = key(77).toString()))) }
        invalid { plan.rekey(emptyMap(), emptyMap()) }
    }

    @Test fun corruptDuplicateOrUnownedRecordsFailBeforeRestore() {
        val data = saved().getString(0)
        invalid { SelectionBackup.decode(JSONArray(listOf(data, data)), physical, groups) }
        invalid { SelectionBackup.decode(JSONArray(listOf(data.dropLast(5))), physical, groups) }
        invalid { SelectionBackup.decode(JSONArray(listOf("a".repeat(400000))), physical, groups) }
        invalid { SelectionBackup.decode(saved(), physical, listOf(source)) }
        invalid { SelectionBackup.decode(saved(), physical + physical.first().copy(id = 70), groups) }
        invalid { saved(row = owner.copy(uuid = key(77).toString())) }
        invalid { saved(row = owner.copy(definition = byteArrayOf(0, 1))) }
        invalid { saved(row = owner.copy(tx = -1, logicalId = null)) }
        invalid { SelectionBackup.decode(saved(), physical, listOf(source, group.copy(frontProxy = 2))) }
    }

    @Test fun legacyEnvelopeAndDetachedEmptyOwner() {
        val legacy = JSONObject("""{"version":1,"profiles":[],"groups":[]}""")
        assertTrue(BackupImportPlan.decode(legacy, true, false, false).selections.isEmpty())
        invalid { BackupImportPlan.validateEnvelope(legacy.put(SelectionBackup.SECTION, saved())) }
        invalid { BackupImportPlan.validateEnvelope(JSONObject("""{"version":2,"profiles":[],"groups":[]}""")) }
        val empty = UserAutoSelect(UserPolicy(UserStrategy.random), emptyList())
        val detached = owner.copy(definition = empty.encode(), sourceId = null)
        val restored = SelectionBackup.decode(saved(row = detached), physical, groups)
        assertNull(restored.owners.single().sourceId)
        assertTrue(UserAutoSelect.decode(restored.owners.single().definition).members.isEmpty())
        invalid { UserRuntimePlan.resolve(profile, detached, group, source, physical) }
    }

    @Test fun copyAndMoveRespectTopologyAndCounters() {
        val target = ProxyGroup(id = 10)
        val (copy, definition) = transferSelection(profile, owner, target, 1, SelectionTransfer.COPY, "New") { 110 }
        assertNotEquals(profile.uuid, copy.uuid)
        assertEquals(110L, definition.logicalId)
        assertEquals(0L, copy.rx + copy.tx)
        assertNotSame(owner.definition, definition.definition)
        assertArrayEquals(owner.definition, definition.definition)
        val (moved, kept) = transferSelection(profile, owner, target, 2, SelectionTransfer.MOVE, "") { error("insert") }
        assertEquals(profile.copy(groupId = 10, userOrder = 2), moved)
        assertSame(owner, kept)
        for (bad in listOf(source, target.copy(frontProxy = 1), target.copy(landingProxy = 2)))
            invalid { transferSelection(profile, owner, bad, 1, SelectionTransfer.COPY, "name") { 110 } }
    }

    @Test fun cancellationRollsBackTheAttemptedStep() {
        var value = 0
        assertThrows(CancellationException::class.java) {
            RestoreTransaction.run(listOf(RestoreStep({ value = 1 }, { value = 0 }))) {
                if (value == 1) throw CancellationException()
            }
        }
        assertEquals(0, value)
    }

    @Test fun unrelatedCandidateRotationDoesNotInvalidateEditor() {
        val initial = UserSelectionSnapshot(source, physical)
        val choices = initial.select(UserPolicy(UserStrategy.random), listOf(key(1)))
        val details = SelectionDetails(1, 8, choices.policy, initial.resolve(choices).states, initial.choices(), null)
        val lines = initial.choices().map { SelectionLine(it.id, "label", "VLESS", it, null, it.uuid) }
        physical[1].vmessBean!!.serverAddress = "changed.invalid"
        UserSelectionSnapshot(source, physical).verifySelected(details, lines)
        physical[0].vmessBean!!.serverAddress = "changed-again.invalid"
        assertThrows(SelectionConflict::class.java) {
            UserSelectionSnapshot(source, physical).verifySelected(details, lines)
        }
    }

    @Test fun singleFileUsesByteLimitAndRemovesBom() {
        assertEquals("я", ProfileFile.read("\uFEFFя".byteInputStream(), 5))
        invalid { ProfileFile.read("яя".byteInputStream(), 3) }
    }
}
