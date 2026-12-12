package com.niefigger.hub.fmt.v2ray

import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.trojan.TrojanBean
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

/** Reconstructed historical layouts, independent of the current serializer. */
class V2RayBackupMigrationTest {
    private fun binary(write: (ByteBufferOutput) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        ByteBufferOutput(out).use { write(it) }
        return out.toByteArray()
    }

    private fun extras(b: ByteBufferOutput) {
        b.writeInt(1)
        b.writeString("Legacy fixture")
        b.writeString("""{"tag":"custom"}""")
        b.writeString("""{"log":{"level":"warn"}}""")
    }

    private fun historical(version: Int, hybrid: Boolean): ByteArray = binary { b ->
        b.writeInt(version)
        b.writeString("example.org"); b.writeInt(443)
        b.writeString("00000000-0000-4000-8000-000000000001")
        b.writeString(""); b.writeInt(-1)
        b.writeString("grpc"); b.writeString("legacy-service")
        if (version < 4) {
            b.writeString("discard-one"); b.writeString("discard-two")
        }
        b.writeString("tls")
        b.writeString("sni.example.org"); b.writeString("h2"); b.writeString("cert")
        b.writeBoolean(true); b.writeString("firefox")
        b.writeString("reality-key"); b.writeString("abcd")
        b.writeBoolean(true)
        if (version < 3) {
            b.writeBoolean(false); b.writeBoolean(true)
        }
        b.writeString("ech-fixture")
        b.writeInt(2)
        if (version >= 2) {
            b.writeBoolean(true); b.writeBoolean(true); b.writeInt(2); b.writeInt(8)
        }
        if (version >= 5) {
            b.writeInt(3); b.writeInt(4); b.writeBoolean(true); b.writeInt(5); b.writeInt(6)
            b.writeBoolean(true); b.writeString("pin"); b.writeString("cipher")
            b.writeBoolean(true); b.writeString("10ms"); b.writeBoolean(true)
            b.writeString("X-Test: fixture"); b.writeString("POST"); b.writeInt(7); b.writeInt(8)
            b.writeBoolean(true); b.writeBoolean(true)
        }
        if (version >= 6) {
            listOf("1.2", "1.3", "curve", "5s", "client-cert", "client-key", "ech.example.org").forEach { b.writeString(it) }
            b.writeBoolean(hybrid)
        }
        if (version >= 7) {
            b.writeString("vless-encryption"); b.writeString("tcp")
        }
        if (version >= 8) {
            listOf("1200", "20", "30", "40", "50", "60", "header", "seed").forEach { b.writeString(it) }
            b.writeBoolean(true)
        }
        if (version >= 9) {
            listOf("engine", "cert-path", "client-cert-path", "client-key-path", "ech-path").forEach { b.writeString(it) }
        }
        if (version >= 10) {
            b.writeString("spoof"); b.writeString("method"); b.writeBoolean(true); b.writeBoolean(true)
        }
        if (version >= 11) b.writeString("""{"connect_timeout":"5s"}""")
        if (version >= 12) {
            b.writeString("30s"); b.writeString("10s"); b.writeBoolean(true)
        }
        if (version >= 13) b.writeString(if (hybrid) "auto" else "disabled")
        if (version >= 14) b.writeString("mldsa-fixture")
        if (version >= 15) b.writeString("edge.invalid")
        extras(b)
    }

    private fun assertHistorical(version: Int, hybrid: Boolean, bean: VMessBean) {
        assertTrue(bean.isVLESS)
        assertEquals("grpc", bean.type)
        assertEquals("legacy-service", bean.path)
        assertEquals("sni.example.org", bean.sni)
        assertEquals("firefox", bean.utlsFingerprint)
        assertEquals("reality-key", bean.realityPubKey)
        assertEquals("abcd", bean.realityShortId)
        assertTrue(bean.enableECH)
        assertEquals("ech-fixture", bean.echConfig)
        assertEquals(2, bean.packetEncoding.toInt())
        assertEquals(version >= 2, bean.enableMux)
        assertEquals(if (version >= 2) 8 else 1, bean.muxConcurrency.toInt())
        assertEquals(if (version >= 5) 3 else 0, bean.muxMaxConnections.toInt())
        assertEquals(version >= 5, bean.muxBrutal)
        assertEquals(if (version >= 5) "X-Test: fixture" else "", bean.transportHeaders)
        assertEquals(if (version >= 6) "1.3" else "", bean.tlsMaxVersion)
        assertEquals(if (version >= 6) "client-key" else "", bean.tlsClientKey)
        val mode = when {
            version < 6 -> "auto"
            !hybrid -> "disabled"
            version < 13 -> "enabled"
            else -> "auto"
        }
        assertEquals(mode, bean.effectiveRealityHybridMode())
        assertEquals(mode != "disabled", bean.realityHybrid)
        assertEquals(if (version >= 7) "vless-encryption" else "", bean.vlessEncryption)
        assertEquals(if (version >= 8) "seed" else "", bean.kcpSeed)
        assertEquals(if (version >= 9) "ech-path" else "", bean.echConfigPath)
        assertEquals(version >= 10, bean.tlsKernelRx)
        assertEquals(if (version >= 11) """{"connect_timeout":"5s"}""" else "", bean.outboundDialer)
        assertEquals(if (version >= 12) "30s" else "", bean.httpIdleTimeout)
        assertEquals(version >= 12, bean.grpcPermitWithoutStream)
        assertEquals(if (version >= 14) "mldsa-fixture" else "", bean.realityMldsa65Verify)
        assertEquals("Legacy fixture", bean.name)
        assertEquals("""{"tag":"custom"}""", bean.customOutboundJson)
        assertEquals("""{"log":{"level":"warn"}}""", bean.customConfigJson)
    }

    @Test fun historicalV2RayVersionsOneThroughFourteen() {
        for (version in 1..15) for (hybrid in listOf(false, true)) {
            val bytes = historical(version, hybrid)
            val backup = KryoConverters.deserializeBackup(VMessBean(), bytes)
            val room = KryoConverters.vmessDeserialize(bytes)
            assertHistorical(version, hybrid, backup)
            assertHistorical(version, hybrid, room)
            assertArrayEquals(KryoConverters.serialize(backup), KryoConverters.serialize(room))
            assertEquals(if (version >= 15) "edge.invalid" else "", backup.grpcAuthority)
            if (version == 15) assertArrayEquals(bytes, KryoConverters.serialize(backup))
        }
    }

    @Test fun historicalTrojanVersionsZeroAndOneRetainPasswordAndTls() {
        for (version in 0..1) {
            val bytes = binary { b ->
                b.writeInt(version)
                b.writeString("example.org"); b.writeInt(443)
                b.writeString("legacy-password"); b.writeString("tls")
                b.writeString("sni.example.org"); b.writeString("h2")
                if (version == 1) b.writeBoolean(true)
                extras(b)
            }
            for (bean in listOf(KryoConverters.trojanDeserialize(bytes),
                KryoConverters.deserializeBackup(TrojanBean(), bytes))) {
                assertEquals("legacy-password", bean.password)
                assertEquals("tls", bean.security)
                assertEquals("sni.example.org", bean.sni)
                assertEquals("h2", bean.alpn)
                assertEquals(version == 1, bean.allowInsecure)
                assertEquals("Legacy fixture", bean.name)
                assertEquals("""{"tag":"custom"}""", bean.customOutboundJson)
                val current = KryoConverters.deserializeBackup(TrojanBean(), KryoConverters.serialize(bean))
                assertEquals(bean.password, current.password)
                assertArrayEquals(KryoConverters.serialize(bean), KryoConverters.serialize(current))
            }
        }
    }
}
