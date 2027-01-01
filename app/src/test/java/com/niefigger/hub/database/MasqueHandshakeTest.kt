package com.niefigger.hub.database

import android.app.Application
import android.os.Parcel
import androidx.room.Room
import com.niefigger.hub.IPv6Mode
import com.niefigger.hub.Key
import com.niefigger.hub.bg.TunAddressPlan
import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.fmt.*
import com.niefigger.hub.fmt.config.*
import com.niefigger.hub.fmt.internal.AutoSelectAdmission
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.util.encoding.Base64Codec
import com.niefigger.hub.util.logging.GeneratorLogPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class MasqueHandshakeTest {
    private fun node(h2: Boolean) = JSONObject().put("type","masque")
        .put("address", if (h2) "162.159.198.2" else "162.159.198.1").put("port",443)
        .put("use_http2",h2).put("credentials",JSONObject().put("ipv4","172.16.0.2/32")
            .put("private_key",if (h2) "MAE=" else "MAI=").put("public_key","MAM="))

    private fun graph(): JSONObject {
        val input = node(false).put("future", JSONObject().put("value", 5))
        assertTrue(MasqueHandshake.canEnable(input))
        val settings = MasqueHandshake.Settings()
        val via = ConfigBean().apply { initializeDefaultValues(); type = 1; config = node(true).toString() }
        return MasqueHandshake.update(input, settings, MasqueHandshake.snapshot(via, settings.address))
    }

    private fun parcel(bytes: ByteArray): JSONArray {
        val p = Parcel.obtain()
        return try {
            p.writeByteArray(bytes)
            JSONArray().put(Base64Codec.encodeUrlWithoutPadding(p.marshall()))
        } finally { p.recycle() }
    }

    @Test fun portableGraph() = kotlinx.coroutines.runBlocking {
        val original = graph()
        val main = original.getJSONArray("outbounds").getJSONObject(0)
        main.getJSONObject(MasqueHandshake.KEY).put("future_option", 42)
        val revised = MasqueHandshake.update(original, MasqueHandshake.settings(original).copy(warmup = true, early = true))
        val bean = SubscriptionFormatParser.parseRaw(revised.toString(), "hd5.json",
            allowAutoSelectDefinitions = true)!!.single() as ConfigBean
        AutoSelectAdmission.checkPortable(bean)
        assertFalse(ProtonWarpProfile.recognizes(revised))
        assertTrue(AutoSelectTopologyPolicy.handshake(bean))
        assertTrue(MasqueHandshake.isProfile(parseUniversal(bean.toUniversalLink()) as ConfigBean))
        assertFalse(MasqueHandshake.recognizes(MasqueHandshake.disable(revised)))
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), HubDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val group = ProxyGroup(id = 1, name = "Standalone")
            db.groupDao().createGroup(group)
            val saved = ProfileManager.insertWithinTransaction(group.id, bean, db.groupDao(), db.proxyDao())
            val backup = JSONObject().put("version", 1).put("groups", parcel(KryoConverters.serialize(group)))
                .put("profiles", parcel(KryoConverters.serialize(saved)))
            val restored = BackupImportPlan.decode(backup, true, false, false).profiles!!.single()
            val exported = JSONObject(restored.exportConfig().first)
            val after = exported.getJSONArray("outbounds").getJSONObject(0)
            assertEquals(5, after.getJSONObject("future").getInt("value"))
            assertEquals(42, after.getJSONObject(MasqueHandshake.KEY).getInt("future_option"))
            assertTrue(MasqueHandshake.settings(exported).warmup && MasqueHandshake.settings(exported).early)
            assertTrue(buildConfig(restored, forExport = true).config.contains(MasqueHandshake.KEY))
        } finally { db.close() }
    }

    @Test fun managedVpn() {
        val bean = MasqueHandshake.parse(graph())
        val tun = TunAddressPlan.legacy()
        val plan = ManagedInboundPolicy.plan(Key.MODE_VPN, false, 2080, 2081, 2082)
        val base = """{"outbounds":[{"type":"direct","tag":"direct"}],"inbounds":[
          {"type":"mixed","tag":"mixed-in","listen":"127.0.0.1","listen_port":2080},
          {"type":"tun","tag":"tun-in","address":["${tun.cidr4}","${tun.cidr6}"]}]}"""
        val config = JSONObject(buildHandshakeConfig(bean, base, plan, tun, IPv6Mode.ENABLE) {})
        assertEquals(2, config.getJSONArray("outbounds").length())
        assertEquals("proxy", config.getJSONObject("route").getString("final"))
        assertEquals("proxy", config.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("detour"))
        assertTrue(runCatching { HandshakeRuntime.rejectRaw(bean.config.replace("nf_", "\\u006ef_")) }.isFailure)
        assertTrue(runCatching { HandshakeRuntime.admit(false, true, false, false, false, null) }.isFailure)
    }

    @Test fun invalidGraphsNeverFlatten() = kotlinx.coroutines.runBlocking {
        for (kind in 0..9) {
            val root = graph()
            val nodes = root.getJSONArray("outbounds")
            val main = nodes.getJSONObject(0)
            val via = nodes.getJSONObject(1)
            when (kind) {
                0 -> main.getJSONObject(MasqueHandshake.KEY).put("helper","proxy")
                1 -> via.put("detour","proxy")
                2 -> main.put("use_http2",true)
                3 -> main.put("tls",JSONObject().put("insecure",true))
                4 -> root.getJSONObject("route").put("final","hd5-helper")
                5 -> root.getJSONObject("dns").put("rules",JSONArray())
                6 -> via.put(MasqueHandshake.KEY,JSONObject())
                7 -> via.put("type","socks")
                8 -> main.remove(MasqueHandshake.KEY)
                9 -> main.getJSONObject(MasqueHandshake.KEY).put("h2_address","127.0.0.1")
            }
            assertFalse(MasqueHandshake.validate(root))
            assertTrue(runCatching { SubscriptionFormatParser.parseRaw(root.toString(), "x.json",
                allowAutoSelectDefinitions = true) }.isFailure)
        }
    }

    @Test fun wgHelper() {
        fun key(seed: Int) = Base64Codec.encode(ByteArray(32) { (seed + it).toByte() })
        val bean = WireGuardBean().apply {
            initializeDefaultValues()
            serverAddress = "192.0.2.11"; serverPort = 51820
            localAddress = "10.2.0.2/32"; wgAllowedIps = "0.0.0.0/0, ::/0"
            privateKey = key(1); peerPublicKey = key(2)
        }
        val s = MasqueHandshake.Settings()
        val via = MasqueHandshake.snapshot(bean, s.address)
        assertTrue(MasqueHandshake.validate(MasqueHandshake.update(node(false), s, via)))
        assertFalse(via.toString().contains(key(1)))
        bean.wgAllowedIps = "10.0.0.0/8"
        assertTrue(runCatching { MasqueHandshake.snapshot(bean, s.address) }.isFailure)
    }

    @Test fun redacted() {
        val stages = listOf(
            "HD5 stage=H3_AUTHENTICATED ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 disable_active_migration=true cid_limit=8 max_udp=1452 max_dgram=65535 idle_ms=30000 version=1 datagrams=true",
            "HD5 stage=MIGRATION_BEGIN ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 socket=CONNECTED network=STABLE transport=NEW",
            "HD5 stage=ADD_PATH_FAILED ms=0 total_ms=100 attempt=1 reason=PEER_MIGRATION_DISABLED helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 transport=NEW",
            "HD5 stage=TEMPORARY_H2_CLEANUP ms=0 total_ms=100 attempt=1 reason=ABORTED helper=RELEASED main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0",
            "HD5 stage=ADD_PATH_OK ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 transport=READY",
        )
        stages.forEach {
            assertEquals(it, GeneratorLogPolicy.handshakeStage("tag $it"))
            assertNull(GeneratorLogPolicy.handshakeStage("$it token=secret"))
        }
        assertTrue(GeneratorLogPolicy.handshakeFailure(stages[2]))
        assertTrue(GeneratorLogPolicy.handshakeFailure(stages[3]))
        assertFalse(GeneratorLogPolicy.handshakeFailure(stages[4]))
        val blocked = "HD5 stage=MIGRATION_BLOCKED ms=0 total_ms=100 attempt=1 reason=PEER_MIGRATION_DISABLED helper=H2 main=QUIC via_tx=7 via_rx=5 direct_tx=0 direct_rx=0 max_rx=0"
        assertTrue(GeneratorLogPolicy.handshakeFailure(blocked))
        for (flag in listOf("true", "false", "UNKNOWN")) {
            val auth = stages[0] + " preferred_address=$flag"
            assertEquals(auth, GeneratorLogPolicy.handshakeStage(auth))
        }
        assertNull(GeneratorLogPolicy.handshakeStage(stages[0] + " preferred_address=192.0.2.1"))
        assertNull(GeneratorLogPolicy.handshakeStage(stages[0].replace("=true", "=unknown")))
        val line = "HD5 stage=DIRECT_ACTIVE ms=3 total_ms=500 attempt=1 reason=OK helper=RELEASED main=VERIFIED via_tx=17 via_rx=10 direct_tx=11 direct_rx=8 max_rx=1200"
        assertEquals(line, GeneratorLogPolicy.handshakeStage("info $line"))
        assertTrue(GeneratorLogPolicy.handshakeFailure(line.replace("DIRECT_ACTIVE", "FAILED")))
        assertNull(GeneratorLogPolicy.handshakeStage("$line other"))
        assertNull(GeneratorLogPolicy.handshakeStage(line.replace("reason=OK","reason=TOKEN")))
        val output = WarpConfExporter.Output("x", graph().toString(), protectedGraph = true)
        assertFalse(output.previewText().contains("private_key"))
        assertEquals(output.text, output.previewText(true))
    }
}
