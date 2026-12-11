package com.niefigger.hub.database

import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.niefigger.hub.GroupType
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.internal.ChainBean
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class BackupSerializationCompatibilityTest {
    private fun binary(write: (ByteBufferOutput) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        ByteBufferOutput(out).use { write(it) }
        return out.toByteArray()
    }

    @Test fun fullGroupRetainsRoutingAndPersistedSubscriptionOptions() {
        val sub = SubscriptionBean().apply {
            initializeDefaultValues()
            type = 0
            link = "https://example.org/sub"
            forceResolve = true
            deduplication = true
            updateWhenConnectedOnly = true
            customUserAgent = "fixture-agent"
            requestHeaders = "Accept: application/json"
            sendDeviceId = true
            sendDeviceInfo = true
            autoUpdate = true
            autoUpdateDelay = 37
            lastUpdated = 12345
            subscriptionUserinfo = "upload=1; download=2"
        }
        val original = ProxyGroup(id = 27, userOrder = 8, ungrouped = false,
            name = "Fixture group", type = GroupType.SUBSCRIPTION, subscription = sub,
            order = 1, isSelector = true, frontProxy = 101, landingProxy = 202)
        val bytes = KryoConverters.serialize(original)
        val restored = KryoConverters.deserializeBackup(ProxyGroup(), bytes)
        assertEquals(27L, restored.id)
        assertEquals(8L, restored.userOrder)
        assertFalse(restored.ungrouped)
        assertEquals("Fixture group", restored.name)
        assertEquals(GroupType.SUBSCRIPTION, restored.type)
        assertEquals(1, restored.order)
        assertTrue(restored.isSelector)
        assertEquals(101L, restored.frontProxy)
        assertEquals(202L, restored.landingProxy)
        val saved = restored.subscription!!
        assertEquals("https://example.org/sub", saved.link)
        assertEquals(true, saved.forceResolve)
        assertEquals(true, saved.deduplication)
        assertEquals(true, saved.updateWhenConnectedOnly)
        assertEquals("fixture-agent", saved.customUserAgent)
        assertEquals("Accept: application/json", saved.requestHeaders)
        assertTrue(saved.sendDeviceId)
        assertTrue(saved.sendDeviceInfo)
        assertFalse(saved.legacyDeviceId)
        assertEquals(true, saved.autoUpdate)
        assertEquals(37, saved.autoUpdateDelay.toInt())
        assertEquals(12345, saved.lastUpdated.toInt())
        assertEquals("upload=1; download=2", saved.subscriptionUserinfo)
        assertArrayEquals(bytes, KryoConverters.serialize(restored))
        assertArrayEquals(KryoConverters.serialize(sub), KryoConverters.serialize(
            KryoConverters.subscriptionDeserialize(KryoConverters.serialize(sub))))
    }

    @Test fun legacySubscriptionVersionOneRetainsFollowingGroupFields() {
        val bytes = binary {
            it.writeInt(1); it.writeLong(27); it.writeLong(8); it.writeBoolean(false)
            it.writeString("Legacy"); it.writeInt(GroupType.SUBSCRIPTION)
            it.writeInt(1); it.writeInt(0); it.writeString("https://example.org/sub")
            it.writeBoolean(false); it.writeBoolean(false); it.writeBoolean(false)
            it.writeString("old-agent"); it.writeBoolean(false); it.writeInt(1440)
            it.writeInt(123); it.writeString("total=100")
            it.writeInt(1); it.writeBoolean(true); it.writeLong(101); it.writeLong(202)
        }
        val group = KryoConverters.deserializeBackup(ProxyGroup(), bytes)
        assertEquals(101L, group.frontProxy)
        assertEquals(202L, group.landingProxy)
        assertEquals("old-agent", group.subscription!!.customUserAgent)
        assertEquals("", group.subscription!!.requestHeaders)
        assertFalse(group.subscription!!.sendDeviceId)
        assertFalse(group.subscription!!.sendDeviceInfo)
    }

    @Test fun versionTwoMarksPreviouslyEnabledIdentityForMigration() {
        fun old(enabled: Boolean) = binary {
            it.writeInt(2); it.writeInt(0); it.writeString("https://example.org/sub")
            it.writeBoolean(false); it.writeBoolean(false); it.writeBoolean(false)
            it.writeString(""); it.writeBoolean(false); it.writeInt(1440)
            it.writeInt(123); it.writeString(null); it.writeString("")
            it.writeBoolean(enabled); it.writeBoolean(false)
        }
        val previous = KryoConverters.subscriptionDeserialize(old(true))
        assertTrue(previous.legacyDeviceId)
        assertTrue(previous.sendDeviceId)
        val saved = KryoConverters.subscriptionDeserialize(KryoConverters.serialize(previous))
        assertTrue(saved.legacyDeviceId)
        assertFalse(KryoConverters.subscriptionDeserialize(old(false)).legacyDeviceId)
    }

    @Test fun legacyGroupVersionZeroDefaultsOnlyNewRoutingFields() {
        // Independent reconstruction of the v0 record; not produced by the current writer.
        val bytes = binary {
            it.writeInt(0)
            it.writeLong(55)
            it.writeLong(9)
            it.writeBoolean(true)
            it.writeString("Legacy group")
            it.writeInt(GroupType.BASIC)
            it.writeInt(1)
        }
        val group = KryoConverters.deserializeBackup(ProxyGroup(), bytes)
        assertEquals(55L, group.id)
        assertEquals(9L, group.userOrder)
        assertTrue(group.ungrouped)
        assertEquals("Legacy group", group.name)
        assertEquals(GroupType.BASIC, group.type)
        assertEquals(1, group.order)
        assertNull(group.subscription)
        assertFalse(group.isSelector)
        assertEquals(-1L, group.frontProxy)
        assertEquals(-1L, group.landingProxy)
    }

    private fun custom() = ConfigBean().apply {
        initializeDefaultValues()
        type = 1
        name = "Custom fixture"
        config = """{"type":"direct","tag":"fixture"}"""
        customOutboundJson = """{"tag":"custom"}"""
        customConfigJson = """{"log":{"level":"warn"}}"""
    }

    @Test fun profileRetainsRowMetadataAndCustomJson() {
        val original = ProxyEntity(id = 71, groupId = 55, userOrder = 12,
            tx = 123, rx = 456, status = 2, ping = 34,
            uuid = "fixture-id", error = "fixture-error").putBean(custom()).apply { dirty = true }
        val bytes = KryoConverters.serialize(original)
        val row = KryoConverters.deserializeBackup(ProxyEntity(), bytes)
        assertEquals(71L, row.id)
        assertEquals(55L, row.groupId)
        assertEquals(12L, row.userOrder)
        assertEquals(123L, row.tx)
        assertEquals(456L, row.rx)
        assertEquals(2, row.status)
        assertEquals(34, row.ping)
        assertEquals("fixture-id", row.uuid)
        assertEquals("fixture-error", row.error)
        assertTrue(row.dirty)
        assertEquals(ProxyEntity.TYPE_CONFIG, row.type)
        val bean = row.requireBean() as ConfigBean
        assertEquals(1, bean.type.toInt())
        assertEquals("Custom fixture", bean.name)
        assertEquals(original.configBean!!.config, bean.config)
        assertEquals(original.configBean!!.customOutboundJson, bean.customOutboundJson)
        assertEquals(original.configBean!!.customConfigJson, bean.customConfigJson)
        assertArrayEquals(bytes, KryoConverters.serialize(row))
    }

    @Test fun nestedChainRowsRetainOrderedReferencesIncludingRepeatedHops() {
        fun chain(id: Long, order: Long, hops: List<Long>) =
            ProxyEntity(id = id, groupId = 55, userOrder = order).putBean(ChainBean().apply {
                initializeDefaultValues()
                name = "Chain $id"
                proxies = hops
            })
        val rows = listOf(ProxyEntity(id = 71, groupId = 55).putBean(custom()),
            chain(72, 2, listOf(71, 71)), chain(73, 3, listOf(72, 71, 72)))
        val restored = rows.map {
            KryoConverters.deserializeBackup(ProxyEntity(), KryoConverters.serialize(it))
        }
        assertEquals(listOf(71L, 72L, 73L), restored.map { it.id })
        assertEquals(listOf(71L, 71L), restored[1].chainBean!!.proxies)
        assertEquals(listOf(72L, 71L, 72L), restored[2].chainBean!!.proxies)
        assertEquals(listOf(0L, 2L, 3L), restored.map { it.userOrder })
        rows.zip(restored).forEach { (a, b) ->
            assertArrayEquals(KryoConverters.serialize(a), KryoConverters.serialize(b))
        }
    }

    @Test fun strictBackupChecksNestedBeanLengthAndRestoresDecoderScope() {
        val bean = KryoConverters.serialize(custom())
        fun row(payload: ByteArray) = binary {
            it.writeInt(0)
            it.writeLong(71)
            it.writeLong(55)
            it.writeInt(ProxyEntity.TYPE_CONFIG)
            it.writeLong(12)
            it.writeLong(0)
            it.writeLong(0)
            it.writeInt(0)
            it.writeInt(0)
            it.writeString("fixture")
            it.writeString(null)
            it.writeVarInt(payload.size, true)
            it.writeBytes(payload)
            it.writeBoolean(false)
        }
        for (payload in listOf(bean.copyOf(bean.size - 1), bean + byteArrayOf(1))) {
            assertTrue(runCatching {
                KryoConverters.deserializeBackup(ProxyEntity(), row(payload))
            }.isFailure)
        }
        assertEquals(71L, KryoConverters.deserializeBackup(ProxyEntity(), row(bean)).id)
        // Normal converter retains its existing null-input behavior after strict failure.
        val sentinel = ConfigBean()
        assertSame(sentinel, KryoConverters.deserialize(sentinel, null))
        assertNull(KryoConverters.configDeserialize(byteArrayOf()))
        assertArrayEquals(byteArrayOf(), KryoConverters.serialize(null))
    }
}
