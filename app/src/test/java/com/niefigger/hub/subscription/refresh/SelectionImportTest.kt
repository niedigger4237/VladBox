package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.GroupType
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.AutoSelectRuntime
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.UUID

class SelectionImportTest {
    private val sub = SubscriptionBean().apply { initializeDefaultValues() }
    private val source = ProxyGroup(type = GroupType.SUBSCRIPTION, name = "Fixture", subscription = sub)
    private val local = ProxyGroup(id = 31)
    private val request = SelectionImport()

    private suspend fun importRows(): List<ProxyEntity> {
        val text = listOf("edge.nf-fixture.net", "127.0.0.1", "10.0.0.1", "8.8.8.8", "[::1]").mapIndexed { i, host ->
            "vless://00000000-0000-4000-8000-000000000001@$host:443?type=tcp&security=tls#Node$i"
        }.joinToString("\n")
        val beans = requireNotNull(SubscriptionFormatParser.parseRaw(Base64.getEncoder().encodeToString(text.toByteArray())))
        val prepared = SubscriptionPreparation.prepare(beans, source, sub) { _, _ -> error("unexpected DNS") }
        val rows = mutableListOf<ProxyEntity>()
        SubscriptionInitialPersistence.insert(source, prepared, SubscriptionRefreshMutation(), { 1L }, { 9L },
            { row ->
                row.id = rows.size + 1L
                row.uuid = UUID(1L, row.id).toString()
                rows.add(row)
                row.id
            }, { rows.size.toLong() })
        return rows
    }

    @Test fun base64ToAutomaticRuntimeAndBackup() = runBlocking {
        val rows = importRows()
        assertEquals(5, rows.size)
        assertEquals(UserStrategy.leastPing, request.strategy)
        assertFalse(request.includeNew)
        assertEquals("Auto Select · Fixture", request.label(source))
        for (strategy in UserStrategy.values()) {
            val model = requireNotNull(request.copy(strategy = strategy, includeNew = true).plan(source, rows, false).model)
            assertTrue(model.policy.includeNew)
            assertEquals(listOf(rows[0].uuid, rows[3].uuid), model.members.map { it.uuid.toString() })
            assertTrue(model.members.all { it.choice == UserChoice.AUTOMATIC })
            val logical = ProxyEntity(id = 55, uuid = UUID(2, 55).toString(), groupId = local.id,
                type = ProxyEntity.TYPE_USER_AUTO_SELECT, selectionName = request.label(source))
            val owner = UserAutoSelectRow(1, logical.uuid, source.id, 1, model.encode(), logicalId = logical.id)
            val groups = listOf(source, local)
            val saved = SelectionBackup.encode(rows + logical, groups, listOf(owner))
            val restored = SelectionBackup.decode(org.json.JSONArray(saved), rows, groups)
            val native = UserRuntimePlan.resolve(restored.logical.single(), restored.owners.single(), local, source, rows).native
            assertEquals(strategy.name, native.strategy)
            val observer = requireNotNull(native.observer)
            assertEquals("https://www.gstatic.com/generate_204", observer["destination"])
            assertEquals("3m", observer["interval"])
            assertEquals("3s", observer["timeout"])
            assertEquals(4, observer["parallelism"])
            assertEquals(true, observer["enable_concurrency"])
            val emitted = AutoSelectRuntime.render(native, logical.id, "group", mutableListOf(), false, false, "")
            assertEquals(3, emitted.outbounds.size)
            assertTrue(emitted.outbounds.drop(1).all { it._hack_config_map["nf_public_server_only"] == true })
        }
    }

    @Test fun observedSelectionsSkipUdpOnlyAtCreationAndRefresh() = runBlocking {
        val rows = importRows()
        rows[3].vmessBean!!.vlessNetwork = "udp"
        val enabled = request.copy(includeNew = true)
        val model = requireNotNull(enabled.plan(source, rows, false).model)
        assertEquals(rows[0].uuid, model.members.single().uuid.toString())
        assertEquals(model, UserSelectionSnapshot(source, rows).additions(model, setOf(rows[3].id)))
        rows[3].vmessBean!!.vlessNetwork = "tcp"
        val refreshed = UserSelectionSnapshot(source, rows).additions(model, setOf(rows[3].id))
        assertEquals(2, refreshed.members.size)
        assertEquals(refreshed, UserSelectionSnapshot(source, rows).additions(refreshed, setOf(rows[3].id)))
    }

    @Test fun skipProviderDuplicateIncompatibleOrEmpty() = runBlocking {
        val rows = importRows()
        val mixed = rows + ProxyEntity(id = 42, groupId = source.id, type = ProxyEntity.TYPE_AUTO_SELECT)
        assertEquals(ImportOutcome.PROVIDER, request.plan(source, mixed, false).outcome)
        assertEquals(ImportOutcome.CREATED, request.copy(alongsideProvider = true).plan(source, mixed, false).outcome)
        assertEquals(ImportOutcome.EXISTS, request.plan(source, rows, true).outcome)
        assertEquals(ImportOutcome.EMPTY, request.plan(source, rows.slice(1..2), false).outcome)
        assertEquals(ImportOutcome.SOURCE, request.plan(source.copy(isSelector = true), rows, false).outcome)
        val blocked = listOf(source, local.copy(isSelector = true), local.copy(frontProxy = 1))
        assertNull(request.destination(blocked))
        assertSame(local, request.destination(blocked + local))
    }
}
