package com.niefigger.hub.database

import android.app.Application
import android.os.Parcel
import androidx.room.Room
import com.niefigger.hub.GroupType
import com.niefigger.hub.IPv6Mode
import com.niefigger.hub.Key
import com.niefigger.hub.bg.TunAddressPlan
import com.niefigger.hub.config.wireguard.ProtonConfExporter
import com.niefigger.hub.config.wireguard.proton.*
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import com.niefigger.hub.data.profile.importGeneratedProtonEndpoint
import com.niefigger.hub.fmt.*
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.config.ProtonWarpProfile
import com.niefigger.hub.fmt.importing.ProfileFile
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.generator.proton.ProtonMasquePreparation
import com.niefigger.hub.generator.warp.MasqueAccount
import com.niefigger.hub.generator.warp.MasqueExporter
import com.niefigger.hub.generator.warp.MasqueKeys
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.ui.generator.proton.ProtonScreenState
import com.niefigger.hub.util.encoding.Base64Codec
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Callable

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class HandshakeRoundTripTest {
    private fun key(offset: Int) = Base64Codec.encode(ByteArray(32) { (it + offset).toByte() })
    private val original = """
        [Interface]
        PrivateKey = ${key(1)}
        Address = 10.2.0.2/32, 2a07:b944::2:2/128
        DNS = 10.2.0.1, 2a07:b944::2:1
        MTU = 1380
        [Peer]
        PublicKey = ${key(2)}
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 192.0.2.70:51820
        PersistentKeepalive = 25
    """.trimIndent()
    private val group = ProxyGroup(id = 1, name = "Test")
    private var registrations = 0
    private fun screen(input: String, http: MasqueExporter.Http) =
        ProtonScreenState(ProtonConfExporter.Options(), ProtonMasquePreparation.Session {
            registrations++
            MasqueAccount.validated(MasqueKeys.generate().privateKeyDer, MasqueKeys.generate().publicKeyDer,
                "172.16.0.2", "2001:db8::2", "162.159.198.1", 443, "device-id", "test-token")
        }).apply {
            selectNativeTransport(ProtonEndpointCatalog.Transport.UDP)
            selectPath(ProtonScreenState.Path.HANDSHAKE)
            changeMasqueHttp(http)
            val token = requireNotNull(beginImport())
            check(publishImport(token, listOf(ProtonParser.Source("test.conf", ProtonImport.read(input.byteInputStream())))))
        }

    private suspend fun ProtonScreenState.idle() = withTimeout(15000) { while (busy) delay(5) }

    private fun record(bytes: ByteArray): JSONArray {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeByteArray(bytes)
            JSONArray().put(Base64Codec.encodeUrlWithoutPadding(parcel.marshall()))
        } finally { parcel.recycle() }
    }

    private fun fixture(name: String, value: String) {
        val dir = System.getenv("NF_WARP_FIXTURES") ?: System.getenv("HD41_CONTRACT") ?: return
        File(dir).mkdirs()
        File(dir, "$name.json").writeText(value)
    }

    private inline fun HubDatabase.use(block: (HubDatabase) -> Unit) {
        try { block(this) } finally { close() }
    }

    private fun db(name: String) = Room.databaseBuilder(RuntimeEnvironment.getApplication(),
        HubDatabase::class.java, name).allowMainThreadQueries().build()

    @Test fun converterToRoomToManagedRuntime() = runBlocking {
        for (http in listOf(MasqueExporter.Http.H2, MasqueExporter.Http.H3)) {
            val before = registrations
            val state = screen(original, http)
            state.convert(this)
            state.idle()
            assertEquals(listOf("10.2.0.1"), state.dnsChoices)
            assertEquals(before, registrations)
            state.selectDns(this, "10.2.0.1")
            state.idle()
            assertNull(state.handshakeError)
            assertNull(state.error)
            assertEquals(before + 1, registrations)
            assertTrue(state.sources.single().text == original)
            val output = requireNotNull(state.result).outputs.single().text
            assertFalse(state.diagnosticsText().contains(key(1)))
            val reopened = screen(output, http)
            reopened.convert(this)
            reopened.idle()
            assertTrue(reopened.reopened)
            assertEquals(before + 1, registrations)
            val dbName = "hd-$http.db"
            var id = 0L
            db(dbName).use { database ->
                database.groupDao().createGroup(group)
                val result = importGeneratedProtonEndpoint(output) { bean ->
                    id = database.runInTransaction(Callable {
                        ProfileManager.insertWithinTransaction(group.id, bean, database.groupDao(), database.proxyDao()).id
                    })
                }
                assertEquals(1, result)
            }
            db(dbName).use { database ->
                val dao = database.proxyDao()
                val row = requireNotNull(dao.getById(id))
                assertTrue(ProtonWarpProfile.isHandshake(requireNotNull(row.configBean)))
                val edit = row.configBean!!.clone().apply { name = "Round trip" }
                ProfileEditorPersistence.saveWithinTransaction(ProfileEditorPersistence.Baseline(row),
                    edit, dao::getById, dao::updateProxy, database.groupDao()::getById)
                val saved = requireNotNull(dao.getById(id))
                assertEquals("Round trip", saved.requireBean().name)
                val portable = saved.exportConfig().first
                fixture("portable-$http", portable)
                assertTrue(ProtonWarpProfile.isHandshake(parseUniversal(saved.requireBean().toUniversalLink()) as ConfigBean))
                val invalid = runCatching { importGeneratedProtonEndpoint(portable) { error("sensitive") } }.exceptionOrNull()
                assertEquals(Code.HD_IMPORT, (invalid as HandshakeIssue).code)
                assertNull(invalid.cause)
                for (file in listOf(true, false)) {
                    val text = if (file) ProfileFile.read(portable.byteInputStream()) else portable
                    val parsed = SubscriptionFormatParser.parseRaw(text, if (file) "test.json" else "",
                        allowAutoSelectDefinitions = true)!!.single() as ConfigBean
                    assertTrue(ProtonWarpProfile.isHandshake(parsed))
                    ProfileManager.insertWithinTransaction(group.id, parsed, database.groupDao(), dao)
                }
                assertEquals(3L, dao.countByGroup(group.id))
                val backup = JSONObject().put("version", 1).put("groups", record(KryoConverters.serialize(group)))
                    .put("profiles", record(KryoConverters.serialize(saved)))
                val plan = BackupImportPlan.decode(backup, true, false, false)
                db("restore-$http.db").use { restored ->
                    restored.groupDao().insert(plan.groups!!)
                    restored.proxyDao().insert(plan.profiles!!)
                    val profile = requireNotNull(restored.proxyDao().getById(id))
                    assertTrue(ProtonWarpProfile.isHandshake(requireNotNull(profile.configBean)))
                    assertTrue(buildConfig(profile, forExport = true).config.contains(ProtonHandshake.KEY))
                    runtime(profile.configBean!!, http)
                    forbidden(profile)
                }
            }
        }
    }

    private fun runtime(bean: ConfigBean, http: MasqueExporter.Http) {
        val tun = TunAddressPlan.legacy()
        val inbounds = ManagedInboundPolicy.plan(Key.MODE_VPN, false, 2080, 2081, 2082)
        val base = """{"dns":{"final":"system"},"outbounds":[{"type":"direct","tag":"direct"}],
            "inbounds":[{"type":"mixed","tag":"mixed-in","listen":"127.0.0.1","listen_port":2080},
            {"type":"tun","tag":"tun-in","address":["${tun.cidr4}","${tun.cidr6}"]}]}"""
        HandshakeRuntime.admit(true, true, false, false, false, "[]")
        val raw = buildHandshakeConfig(bean, base, inbounds, tun, IPv6Mode.ENABLE) {}
        val root = JSONObject(raw)
        val wg = root.getJSONArray("endpoints").getJSONObject(0)
        assertFalse(wg.has("detour"))
        assertEquals("stop", wg.getJSONObject(ProtonHandshake.KEY).getString("on_failure"))
        assertEquals("10.2.0.1", wg.getJSONObject(ProtonHandshake.KEY).getString("probe_dns"))
        assertEquals(1380, wg.getInt("mtu"))
        assertEquals("2a07:b944::2:2/128", wg.getJSONArray("address").getString(1))
        val peer = wg.getJSONArray("peers").getJSONObject(0)
        assertEquals("::/0", peer.getJSONArray("allowed_ips").getString(1))
        assertEquals(25, peer.getInt("persistent_keepalive_interval"))
        assertEquals(1, root.getJSONArray("outbounds").length())
        assertEquals(http == MasqueExporter.Http.H2, root.getJSONArray("outbounds").getJSONObject(0).getBoolean("use_http2"))
        val servers = root.getJSONObject("dns").getJSONArray("servers")
        assertEquals(1, servers.length())
        assertEquals("proxy", servers.getJSONObject(0).getString("detour"))
        assertEquals("10.2.0.1", servers.getJSONObject(0).getString("server"))
        assertEquals("proxy", root.getJSONObject("route").getString("final"))
        assertEquals("hijack-dns", root.getJSONObject("route").getJSONArray("rules").getJSONObject(0).getString("action"))
        fixture("hd41-$http", raw)
    }

    private fun forbidden(row: ProxyEntity) {
        fun rejected(block: () -> Unit) {
            assertEquals(Code.HD_GROUP, assertThrows(HandshakeIssue::class.java, block).code)
        }
        val chain = ProxyEntity(id = row.id + 1, groupId = group.id).putBean(ChainBean().apply {
            initializeDefaultValues()
            proxies = listOf(row.id)
        })
        val destination = group.copy(id = 9)
        fun move(target: ProxyGroup, write: (ProxyEntity) -> Int) =
            ProfileEditorPersistence.moveWithinTransaction(row.id, group.id, target.id,
                { row }, { if (it == group.id) group else target }, write)
        rejected { move(destination.copy(isSelector = true)) { error("unexpected write") } }
        rejected { move(destination.copy(landingProxy = 5)) { error("unexpected write") } }
        val moved = move(destination) { 1 }
        assertTrue(ProtonWarpProfile.isHandshake(requireNotNull(moved.updated.configBean)))
        assertEquals(destination.id, moved.updated.groupId)

        val permanent = row.configBean!!.clone()
        val graph = JSONObject(permanent.config)
        graph.getJSONArray("endpoints").getJSONObject(0).apply {
            remove(ProtonHandshake.KEY)
            put("detour", ProtonMasqueChain.OUTER)
        }
        permanent.config = graph.toString()
        assertEquals(Code.HD_STRUCTURE, assertThrows(HandshakeIssue::class.java) {
            ProfileEditorPersistence.saveWithinTransaction(ProfileEditorPersistence.Baseline(row), permanent,
                { row }, { error("unexpected write") }, { group })
        }.code)
        rejected { BackupProfileGraph.validate(listOf(row, chain), listOf(group)) }
        rejected { AutoSelectTopologyPolicy.requireChain(chain.requireBean()) { row } }
        for (other in listOf(group.copy(isSelector = true), group.copy(frontProxy = row.id),
            group.copy(landingProxy = row.id), group.copy(type = GroupType.SUBSCRIPTION))) {
            rejected { BackupProfileGraph.validate(listOf(row), listOf(other)) }
        }
        rejected { AutoSelectTopologyPolicy.requireGroup(group.copy(frontProxy = row.id), emptyList()) { row } }
        rejected { AutoSelectTopologyPolicy.requireGroup(group.copy(landingProxy = row.id), emptyList()) { row } }
    }

    @Test fun runtimeRejectionsAreTyped() {
        fun denied(vpn: Boolean = true, supported: Boolean = true, bypass: Boolean = false,
                   custom: Boolean = false, dns: String = "[]") = assertThrows(HandshakeIssue::class.java) {
            HandshakeRuntime.admit(vpn, supported, bypass, custom, false, dns)
        }.code
        assertEquals(Code.HD_VPN, denied(vpn = false))
        assertEquals(Code.HD_CORE, denied(supported = false))
        assertEquals(Code.HD_CAPTURE, denied(bypass = true))
        assertEquals(Code.HD_ROUTING, denied(custom = true))
        assertEquals(Code.HD_ROUTING, denied(dns = "broken"))
    }

    @Test fun invalidSourceStopsBeforeRegistration() = runBlocking {
        for ((input, code) in listOf(
            original.replace("10.2.0.1, ", "") to Code.HD_DNS,
            original.replace("10.2.0.1", "1.1.1.1") to Code.HD_DNS,
            original.replace("192.0.2.70", "[2001:db8::7]") to Code.HD_PEER,
            original.replace("0.0.0.0/0, ", "") to Code.HD_PEER,
            original.replace("[Peer]", "Jc = 4\n[Peer]") to Code.HD_TRANSPORT,
            original.replace("[Peer]", "[Broken]") to Code.HD_STRUCTURE,
        )) {
            val state = screen(input, MasqueExporter.Http.H2)
            state.convert(this)
            state.idle()
            assertEquals(code, state.handshakeError)
            assertTrue(state.diagnosticsText().contains(code.name))
            assertFalse(state.diagnosticsText().contains(key(1)))
        }
        assertEquals(0, registrations)
    }
}
