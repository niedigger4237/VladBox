package com.niefigger.hub.fmt

import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.tuic.TuicBean
import com.niefigger.hub.proxy.legacy.LegacyPluginBean
import java.io.ByteArrayOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Independent synthetic historical layouts; no live profiles or network operations. */
class RemainingBackupMigrationTest {
    private fun binary(version: Int, write: (ByteBufferOutput) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        ByteBufferOutput(out).use { b ->
            b.writeInt(version)
            b.writeString("example.org")
            b.writeInt(443)
            write(b)
            b.writeInt(1)
            b.writeString("Legacy fixture")
            b.writeString("")
            b.writeString("")
        }
        return out.toByteArray()
    }

    @Test fun hysteriaVersionsZeroThroughSevenPreserveLegacyPortAndMtuLayout() {
        for (version in 0..7) {
            val bytes = binary(version) { b ->
                if (version >= 7) b.writeInt(2)
                b.writeInt(1); b.writeString("auth")
                if (version >= 3) b.writeInt(0)
                b.writeString("obfs"); b.writeString("sni.example.org")
                if (version >= 2) b.writeString("h3")
                b.writeInt(12); b.writeInt(34); b.writeBoolean(true)
                if (version >= 1) {
                    b.writeString("ca"); b.writeInt(100); b.writeInt(200)
                    if (version != 4) b.writeBoolean(true)
                }
                if (version >= 5) b.writeInt(19)
                if (version >= 6) b.writeString("443,5000-5002")
            }
            for (bean in listOf(KryoConverters.hysteriaDeserialize(bytes),
                KryoConverters.deserializeBackup(HysteriaBean(), bytes))) {
                assertEquals(if (version >= 7) 2 else 1, bean.protocolVersion.toInt())
                assertEquals("auth", bean.authPayload)
                assertEquals("obfs", bean.obfuscation)
                assertEquals(if (version >= 2) "h3" else "", bean.alpn)
                assertEquals(12, bean.uploadMbps.toInt())
                assertEquals(34, bean.downloadMbps.toInt())
                assertEquals(if (version >= 1) 100 else 0, bean.streamReceiveWindow.toInt())
                assertEquals(version >= 1 && version != 4, bean.disableMtuDiscovery)
                assertEquals(if (version >= 5) 19 else 10, bean.hopInterval.toInt())
                assertEquals(if (version >= 6) "443,5000-5002" else "443", bean.serverPorts)
                assertEquals("Legacy fixture", bean.name)
                val current = KryoConverters.serialize(bean)
                assertArrayEquals(current, KryoConverters.serialize(
                    KryoConverters.deserializeBackup(HysteriaBean(), current)))
            }
        }
    }

    @Test fun tuicLegacyVersionsKeepVersionFourDefaultAndCredentials() {
        for (version in 0..2) {
            val bytes = binary(version) { b ->
                b.writeString("token"); b.writeString("ca"); b.writeString("native")
                b.writeString("cubic"); b.writeString("h3")
                b.writeBoolean(true); b.writeBoolean(true); b.writeInt(1300); b.writeString("sni.example.org")
                if (version >= 1) { b.writeBoolean(true); b.writeBoolean(true) }
                if (version >= 2) { b.writeString("{}"); b.writeInt(5); b.writeString("fixture-uuid") }
            }
            for (bean in listOf(KryoConverters.tuicDeserialize(bytes),
                KryoConverters.deserializeBackup(TuicBean(), bytes))) {
                assertEquals("token", bean.token)
                assertEquals("ca", bean.caText)
                assertEquals("h3", bean.alpn)
                assertEquals(1300, bean.mtu.toInt())
                assertEquals(version >= 1, bean.fastConnect)
                assertEquals(version >= 1, bean.allowInsecure)
                assertEquals(if (version >= 2) 5 else 4, bean.protocolVersion.toInt())
                assertEquals(if (version >= 2) "fixture-uuid" else "", bean.uuid)
                assertEquals("Legacy fixture", bean.name)
                val current = KryoConverters.serialize(bean)
                assertArrayEquals(current, KryoConverters.serialize(
                    KryoConverters.deserializeBackup(TuicBean(), current)))
            }
        }
    }

    @Test fun naiveHistoricalFieldOrderAndDefaults() {
        for (version in 0..4) {
            val bytes = binary(version) { b ->
                b.writeString("https"); b.writeString("user"); b.writeString("pass")
                b.writeString("X-Test: fixture")
                if (version >= 2) { b.writeString("cert"); b.writeString("sni.example.org") }
                if (version >= 1) b.writeInt(3)
                if (version >= 3) b.writeBoolean(true)
                if (version >= 4) b.writeString("low")
            }
            for (bean in listOf(KryoConverters.naiveDeserialize(bytes),
                KryoConverters.deserializeBackup(NaiveBean(), bytes))) {
                assertEquals("user", bean.username)
                assertEquals("pass", bean.password)
                assertEquals("X-Test: fixture", bean.extraHeaders)
                assertEquals(if (version >= 2) "cert" else "", bean.certificates)
                assertEquals(if (version >= 2) "sni.example.org" else "", bean.sni)
                assertEquals(if (version >= 1) 3 else 0, bean.insecureConcurrency.toInt())
                assertEquals(version >= 3, bean.sUoT)
                assertEquals(if (version >= 4) "low" else "automatic", bean.memoryProfile)
                assertEquals("Legacy fixture", bean.name)
                if (version == 4) assertArrayEquals(bytes, KryoConverters.serialize(bean))
            }
        }
    }

    @Test fun legacyPluginBackupPreservesReservedTypeAndPayload() {
        val bean = LegacyPluginBean().apply {
            initializeDefaultValues()
            plgId = "fixture.plugin"
            protocolId = "fixture.protocol"
            sharedStorage = JSONObject().put("fixture", "value")
            name = "Legacy fixture"
        }
        val original = ProxyEntity(id = 17, groupId = 5, userOrder = 9).putBean(bean)
        val bytes = KryoConverters.serialize(original)
        val row = KryoConverters.deserializeBackup(ProxyEntity(), bytes)
        assertEquals(999, row.type)
        assertEquals(17L, row.id)
        assertEquals(5L, row.groupId)
        assertEquals(9L, row.userOrder)
        assertFalse(row.haveLink())
        val restored = row.nekoBean!!
        assertEquals("fixture.plugin", restored.plgId)
        assertEquals("fixture.protocol", restored.protocolId)
        assertEquals("value", restored.sharedStorage.getString("fixture"))
        assertEquals("Legacy fixture", restored.name)
        assertArrayEquals(bytes, KryoConverters.serialize(row))
    }
}
