package com.niefigger.hub.fmt.wireguard

import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.SnPayload
import com.niefigger.hub.fmt.parseUniversal
import com.niefigger.hub.fmt.toUniversalLink
import java.io.ByteArrayOutputStream
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class WireGuardSnMigrationTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val peer = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 33).toByte() })
    private val extraPeers = """[{"address":"peer.example.org","port":51821,"public_key":"$peer","allowed_ips":["10.10.0.0/16"],"persistent_keepalive_interval":0}]"""
    private val dialer = """{"connect_timeout":"5s","routing_mark":"0x1234"}"""

    /** Independent fixtures for the historical layouts accepted by the reader.
     * Do not obtain them by truncating current serialize() output. */
    private fun historical(version: Int): ByteArray {
        val out = ByteArrayOutputStream()
        ByteBufferOutput(out).use { b ->
            b.writeInt(version)
            b.writeString("example.org"); b.writeInt(51820)
            b.writeString("10.0.0.2/32"); b.writeString(key)
            b.writeString(peer); b.writeString(""); b.writeInt(0)
            b.writeString("AQL/")
            if (version >= 3) {
                listOf(4, 40, 70, 12, 13, 14, 32).forEach { b.writeInt(it) }
                listOf("100-110", "200-210", "300-310", "400-410",
                    "<b 0x01>", "<b 0x02>", "<b 0x03>", "<b 0x04>", "<b 0x05>").forEach { b.writeString(it) }
            }
            if (version >= 4) {
                listOf(key, "10-20", "120", "5", "180", "10", "90").forEach { b.writeString(it) }
                b.writeBoolean(true); b.writeBoolean(true)
            }
            if (version >= 5) {
                b.writeInt(0); b.writeBoolean(true); b.writeInt(2); b.writeString("30s")
            }
            if (version >= 6) {
                b.writeString("wgfixture"); b.writeInt(51822)
                b.writeString("endpoint_independent"); b.writeString("address_dependent")
                b.writeInt(128); b.writeInt(32); b.writeBoolean(true)
                b.writeString("10.0.0.0/8"); b.writeString(extraPeers)
            }
            if (version >= 7) b.writeString(dialer)
            if (version >= 8) b.writeString("proton_tcp")
            if (version >= 9) b.writeString("fixture.example")
            if (version >= 10) b.writeBoolean(true)
            if (version >= 11) { b.writeInt(128); b.writeBoolean(true); b.writeString("chrome_133"); b.writeInt(10) }
            if (version >= 12) { b.writeString("quic"); b.writeString("fixture.example"); b.writeString("firefox") }
            if (version >= 13) b.writeString("adaptive")
            b.writeInt(1); b.writeString("Legacy WG"); b.writeString(""); b.writeString("")
        }
        return out.toByteArray()
    }

    @Test fun historicalLayoutsKeepValuesAndInitializeOnlyMissingFields() {
        val defaults = WireGuardBean().apply { initializeDefaultValues() }
        for (version in 0..13) {
            val bytes = historical(version)
            for (link in listOf("sn://wg:" + Base64.getEncoder().encodeToString(bytes),
                "sn://wg?" + SnPayload.encode(bytes))) {
                val bean = parseUniversal(link) as WireGuardBean
                assertEquals("example.org", bean.serverAddress)
                assertEquals("Legacy WG", bean.name)
                assertEquals(key, bean.privateKey)
                assertEquals(peer, bean.peerPublicKey)
                assertEquals(0, bean.mtu.toInt())
                assertEquals("AQL/", bean.reserved)
                assertEquals(version >= 3, bean.isAmnezia)
                assertEquals(version >= 4, bean.is31)
                assertEquals(if (version >= 3) 32 else 0, bean.awgS4.toInt())
                assertEquals(if (version >= 3) "400-410" else "", bean.awgH4)
                assertEquals(if (version >= 3) "<b 0x05>" else "", bean.awgI5)
                assertEquals(if (version >= 4) key else "", bean.awgHpk)
                assertEquals(if (version >= 4) "5" else "", bean.awgRekeyTimeout)
                assertEquals(version >= 4, bean.awgRandomTrailers)
                assertEquals(if (version >= 5) 0 else defaults.persistentKeepalive.toInt(), bean.persistentKeepalive.toInt())
                assertEquals(if (version >= 5) 2 else 0, bean.workers.toInt())
                assertEquals(if (version >= 6) 51822 else 0, bean.wgListenPort.toInt())
                assertEquals(if (version >= 6) "10.0.0.0/8" else defaults.wgAllowedIps, bean.wgAllowedIps)
                assertEquals(if (version >= 6) extraPeers else "", bean.wgExtraPeers)
                assertEquals(if (version >= 7) dialer else "", bean.wgDialer)
                assertEquals(if (version >= 8) "proton_tcp" else "", bean.wgTransport)
                assertEquals(if (version >= 9) "fixture.example" else "", bean.wgStealthServerName)
                assertEquals(version >= 10, bean.wgStealthRecordFragment)
                assertEquals(if (version >= 12) "quic" else "", bean.awgIp)
                assertEquals(if (version >= 12) "fixture.example" else "", bean.awgId)
                assertEquals(if (version >= 12) "firefox" else "", bean.awgIb)
                assertEquals(if (version >= 13) "adaptive" else "", bean.wgTcpByeDpiStrategy)
                assertEquals(bean.toUniversalLink(), parseUniversal(bean.toUniversalLink()).toUniversalLink())
            }
        }
    }

    private fun plain() = WireGuardBean().apply {
        initializeDefaultValues()
        serverAddress = "example.org"; serverPort = 51820
        localAddress = "10.0.0.2/32,fd00::2/128"
        privateKey = key; peerPublicKey = peer
        mtu = 0; persistentKeepalive = 0
    }

    private fun endpoint(bean: WireGuardBean) =
        JsonParser.parseString(Gson().toJson(buildSingBoxEndpointWireguardBean(bean, fastHandshakeRetry = true).asMap()))

    @Test fun snKeepsEffectiveEndpointForPlainAndAwgVariants() {
        val warp = plain().apply { reserved = "AQL/" }
        val multi = plain().apply {
            wgAllowedIps = "0.0.0.0/0"; wgExtraPeers = extraPeers
            wgDialer = dialer; wgListenPort = 51822
        }
        val awg1 = plain().apply {
            awgJc = 4; awgJmin = 40; awgJmax = 70
            awgS1 = 12; awgS2 = 13
            awgH1 = "100"; awgH2 = "200"; awgH3 = "300"; awgH4 = "400"
        }
        val awg2 = awg1.clone().apply {
            awgS3 = 14; awgS4 = 32
            awgH1 = "100-110"; awgH2 = "200-210"
            awgI1 = "<b 0x01>"; awgI5 = "<b 0x05>"
        }
        val awg31 = awg2.clone().apply {
            awgHpk = key; awgCpa = "10-20"; awgRekeyTimeout = "5"
            awgRandomTrailers = true; awgDisableCookies = true
            // Legacy stored field must not become a runtime AWG option.
            reserved = "AQL/"
        }
        for (source in listOf(warp, multi, awg1, awg2, awg31)) {
            val restored = parseUniversal(source.toUniversalLink()) as WireGuardBean
            assertEquals(source.isAmnezia, restored.isAmnezia)
            assertEquals(source.is31, restored.is31)
            assertEquals(0, restored.mtu.toInt())
            assertEquals(0, restored.persistentKeepalive.toInt())
            assertEquals(endpoint(source), endpoint(restored))
            if (restored.isAmnezia) assertNull(buildSingBoxEndpointWireguardBean(restored).peers.first().reserved)
        }
        assertEquals(listOf(1, 2, 255), buildSingBoxEndpointWireguardBean(
            parseUniversal(warp.toUniversalLink()) as WireGuardBean).peers.first().reserved)
        assertEquals(1376, effectiveWireGuardMtu(parseUniversal(awg2.toUniversalLink()) as WireGuardBean))
        assertEquals(2, buildSingBoxEndpointWireguardBean(parseUniversal(multi.toUniversalLink()) as WireGuardBean).peers.size)
    }

    // Independent expected field inventory for the binary fixtures above.
    // Compare values, not AbstractBean.equals(), which itself serializes the bean.
    private fun versionFields(): Map<Int, Map<String, Any>> = linkedMapOf(
        0 to mapOf("localAddress" to "10.0.0.2/32", "privateKey" to key,
            "peerPublicKey" to peer, "peerPreSharedKey" to "", "mtu" to 0, "reserved" to "AQL/"),
        3 to mapOf("awgJc" to 4, "awgJmin" to 40, "awgJmax" to 70,
            "awgS1" to 12, "awgS2" to 13, "awgS3" to 14, "awgS4" to 32,
            "awgH1" to "100-110", "awgH2" to "200-210", "awgH3" to "300-310", "awgH4" to "400-410",
            "awgI1" to "<b 0x01>", "awgI2" to "<b 0x02>", "awgI3" to "<b 0x03>",
            "awgI4" to "<b 0x04>", "awgI5" to "<b 0x05>"),
        4 to mapOf("awgHpk" to key, "awgCpa" to "10-20", "awgRekeyAfter" to "120",
            "awgRekeyTimeout" to "5", "awgRejectAfter" to "180", "awgKeepaliveTimeout" to "10",
            "awgMaxHandshake" to "90", "awgRandomTrailers" to true, "awgDisableCookies" to true),
        5 to mapOf("persistentKeepalive" to 0, "system" to true, "workers" to 2, "udpTimeout" to "30s"),
        6 to mapOf("wgInterfaceName" to "wgfixture", "wgListenPort" to 51822,
            "wgUdpMapping" to "endpoint_independent", "wgUdpFiltering" to "address_dependent",
            "wgUdpNatMax" to 128, "wgBuffers" to 32, "wgDisablePauses" to true,
            "wgAllowedIps" to "10.0.0.0/8", "wgExtraPeers" to extraPeers),
        7 to mapOf("wgDialer" to dialer),
        8 to mapOf("wgTransport" to "proton_tcp"),
        9 to mapOf("wgStealthServerName" to "fixture.example"),
        10 to mapOf("wgStealthRecordFragment" to true),
        11 to mapOf("wgStealthPadding" to 128, "wgStealthFragment" to true, "wgStealthFingerprint" to "chrome_133", "wgStealthTimeout" to 10),
        12 to mapOf("awgIp" to "quic", "awgId" to "fixture.example", "awgIb" to "firefox"),
        13 to mapOf("wgTcpByeDpiStrategy" to "adaptive")
    )

    private fun expectedFields(version: Int): Map<String, Any> = buildMap {
        for ((introduced, fields) in versionFields()) {
            for ((name, value) in fields) {
                put(name, if (version >= introduced) value else when (name) {
                    "persistentKeepalive" -> 25
                    "wgAllowedIps" -> "0.0.0.0/0, ::/0"
                    else -> when (value) {
                        is Int -> 0
                        is Boolean -> false
                        else -> ""
                    }
                })
            }
        }
    }

    private fun assertStoredFields(version: Int, bean: WireGuardBean) {
        val expected = expectedFields(version)
        val fields = WireGuardBean::class.java.declaredFields.filter {
            java.lang.reflect.Modifier.isPublic(it.modifiers) &&
                !java.lang.reflect.Modifier.isStatic(it.modifiers)
        }
        assertEquals("field inventory", expected.keys, fields.map { it.name }.toSet())
        for (field in fields) {
            assertEquals("v$version: ${field.name}", expected[field.name], field.get(bean))
        }
        assertEquals("example.org", bean.serverAddress)
        assertEquals(51820, bean.serverPort.toInt())
        assertEquals("Legacy WG", bean.name)
        assertEquals("", bean.customOutboundJson)
        assertEquals("", bean.customConfigJson)
    }

    @Test fun historicalBinaryLayoutsPreserveEveryFieldInRoomAndBackupDecoders() {
        for (version in 0..13) {
            val bytes = historical(version)
            assertStoredFields(version, KryoConverters.wireguardDeserialize(bytes))
            assertStoredFields(version, KryoConverters.deserializeBackup(WireGuardBean(), bytes))
        }
    }

    @Test fun currentWriterMatchesIndependentVersionTwelveAndThirteenLayouts() {
        val bean = WireGuardBean().apply {
            initializeDefaultValues()
            serverAddress = "example.org"
            serverPort = 51820
            name = "Legacy WG"
        }
        for (version in 12..13) {
            for ((name, value) in expectedFields(version)) {
                WireGuardBean::class.java.getField(name).set(bean, value)
            }
            assertArrayEquals(historical(version), KryoConverters.serialize(bean))
            assertStoredFields(version, bean.clone())
        }
    }

    @Test fun fullProfileBackupPreservesAllWireGuardVariantsAndLocalOverrides() {
        for (version in listOf(0, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13)) {
            val bean = KryoConverters.deserializeBackup(WireGuardBean(), historical(version))
            bean.peerPreSharedKey = key
            bean.customOutboundJson = """{"tag":"fixture"}"""
            bean.customConfigJson = """{"log":{"level":"warn"}}"""
            val original = ProxyEntity(id = 71, groupId = 19, userOrder = 8).putBean(bean)
            val bytes = KryoConverters.serialize(original)
            val restored = KryoConverters.deserializeBackup(ProxyEntity(), bytes)
            assertEquals(ProxyEntity.TYPE_WG, restored.type)
            assertEquals(71L, restored.id)
            assertEquals(19L, restored.groupId)
            assertEquals(8L, restored.userOrder)
            val saved = restored.wgBean!!
            for (name in expectedFields(version).keys) {
                val field = WireGuardBean::class.java.getField(name)
                assertEquals("v$version: $name", field.get(bean), field.get(saved))
            }
            assertEquals(bean.name, saved.name)
            assertEquals(bean.customOutboundJson, saved.customOutboundJson)
            assertEquals(bean.customConfigJson, saved.customConfigJson)
            assertArrayEquals(bytes, KryoConverters.serialize(restored))
        }
    }
}
