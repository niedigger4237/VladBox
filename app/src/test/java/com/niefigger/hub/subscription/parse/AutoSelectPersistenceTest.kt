package com.niefigger.hub.subscription.parse

import com.niefigger.hub.database.BackupImportPlan
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.AutoSelectRuntime
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.internal.AutoSelectBean
import org.junit.Assert.*
import org.junit.Test

class AutoSelectPersistenceTest {
    private fun bean() = AutoSelectBean().apply {
        initializeDefaultValues()
        name = "Fixture auto"
        definition = """{"version":1,"tag":"fixture","fallbackPolicy":"fail-closed","members":[{"tag":"proxy","protocol":"vless","settings":{"address":"example.org","port":443,"id":"00000000-0000-4000-8000-000000000001"}}],"strategy":{"type":"leastPing"},"monitorKind":"OBSERVATORY","monitorSettings":{},"observedTags":["proxy"]}"""
    }

    @Test fun entityAndNestedBackupRoundTripPreserveIdentityAndDefinition() {
        val original = ProxyEntity(id = 91, uuid = "fixture-91", groupId = 8, userOrder = 2, tx = 123, rx = 456).putBean(bean())
        assertEquals(ProxyEntity.TYPE_AUTO_SELECT, original.type)
        assertFalse(original.haveLink())
        assertFalse(original.haveStandardLink())
        assertEquals("Auto Select", original.displayType())
        val bytes = KryoConverters.serialize(original)
        val row = KryoConverters.deserializeBackup(ProxyEntity(), bytes)
        assertEquals(91L, row.id)
        assertEquals(original.uuid, row.uuid)
        BackupImportPlan.validateRuntimeAdmission(listOf(row))
        assertEquals(8L, row.groupId)
        assertEquals(2L, row.userOrder)
        assertEquals(123L, row.tx)
        assertEquals(456L, row.rx)
        assertEquals(original.displayName(), row.displayName())
        assertEquals(original.autoSelectBean!!.definition, row.autoSelectBean!!.definition)
        assertSame(row.autoSelectBean, row.requireBean())
        assertArrayEquals(bytes, KryoConverters.serialize(row))
        assertEquals(row.displayName(), row.autoSelectBean!!.clone().name)
        assertFalse(row.requireBean().canTCPing())
    }

    @Test fun columnConverterUsesStrictDecode() {
        val original = bean()
        val bytes = KryoConverters.serialize(original)
        assertNull(KryoConverters.autoSelectDeserialize(byteArrayOf()))
        assertEquals(original.definition, KryoConverters.autoSelectDeserialize(bytes).definition)
        assertTrue(runCatching { KryoConverters.autoSelectDeserialize(bytes.copyOf(bytes.size - 1)) }.isFailure)
        assertTrue(runCatching { KryoConverters.autoSelectDeserialize(bytes + byteArrayOf(0)) }.isFailure)
    }

    @Test fun switchingBeanClearsUnusedColumnAndLegacyPayloadStillWorks() {
        val row = ProxyEntity().putBean(bean())
        val config = ConfigBean().apply {
            initializeDefaultValues()
            type = 1
            config = """{"type":"direct"}"""
        }
        row.putBean(config)
        assertNull(row.autoSelectBean)
        val restored = KryoConverters.deserializeBackup(ProxyEntity(), KryoConverters.serialize(row))
        assertEquals(ProxyEntity.TYPE_CONFIG, restored.type)
        assertEquals(config.config, restored.configBean!!.config)
        assertNull(restored.autoSelectBean)
        row.putBean(bean())
        assertNull(row.configBean)
    }

    @Test fun standaloneCanRestoreButChainRemainsClosed() {
        val row = ProxyEntity(id = 3).putBean(bean())
        AutoSelectRuntime.checkTopology(row, listOf(row))
        val chain = ProxyEntity(id = 4, type = ProxyEntity.TYPE_CHAIN)
        assertThrows(IllegalArgumentException::class.java) { AutoSelectRuntime.checkTopology(chain, listOf(row)) }
        assertThrows(IllegalArgumentException::class.java) { AutoSelectRuntime.checkTopology(row, listOf(chain, row)) }
        BackupImportPlan.validateRuntimeAdmission(listOf(row))
        row.autoSelectBean!!.definition = "{}"
        assertTrue(runCatching { BackupImportPlan.validateRuntimeAdmission(listOf(row)) }.isFailure)
        BackupImportPlan.validateRuntimeAdmission(emptyList())
    }
}
