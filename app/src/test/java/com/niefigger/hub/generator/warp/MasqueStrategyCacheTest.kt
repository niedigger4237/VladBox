package com.niefigger.hub.generator.warp

import com.niefigger.hub.ui.generator.warp.WarpViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** Real files and authenticated encryption. All network operations are deterministic fakes. */
class MasqueStrategyCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "cache")
    private val account = MasqueAccount.validated(MasqueKeys.generate().privateKeyDer, MasqueKeys.generate().publicKeyDer,
        "172.16.0.2", "2001:db8::2", "162.159.198.1", 443, "private-device", "secret-token")
    private fun asset(name: String) = javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }
    private val pool = MasquePool(asset("generator/masque_endpoints.json"))
    private val adaptive = MasqueOptions(mode = MasqueMode.ADAPTIVE)
    private val choices = pool.candidates(account, MasqueExporter.Settings(), adaptive)
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val protection = object : MasqueProtection {
        override fun seal(data: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return cipher.iv + cipher.doFinal(data)
        }
        override fun open(blob: ByteArray): ByteArray {
            if (blob.size < 28) throw CorruptMasqueCache()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(0, 12)))
            return try { cipher.doFinal(blob, 12, blob.size - 12) }
            catch (_: BadPaddingException) { throw CorruptMasqueCache() }
        }
    }
    private var now = 1_800_000_000_000L
    // Host JVM tests must also replace existing entries atomically when run on Windows.
    private fun cache() = MasqueStrategyCache(file, protection, { now }) { temp, target ->
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    private fun net(id: String = "private-wifi", handle: String = "handle-A", kind: String = "wifi",
                    route: String = "private-gateway", v6: Boolean = true) =
        MasqueNetwork.capture(handle, kind, id, true, v6, listOf(route))!!
    private suspend fun ticket(network: MasqueNetwork = net(), policy: String = "H2") =
        cache().lookup(account, network, policy, choices)!!
    private fun selector() = MasqueSelection(cache = cache())

    @Test fun rebootAccountRouteExpiryAndNoCleartext() = runBlocking {
        val auto = choices.first { it.choice.fallback != null }.choice
        assertTrue(cache().remember(ticket(), auto, 21, now))
        val again = ticket(net(handle = "after-reboot"))
        assertEquals(auto, again.candidate)
        assertEquals(now, again.checkedAt)
        assertEquals(21, again.latency)
        for (network in listOf(net("other-wifi"), net(route = "other-gateway"), net(v6 = false),
            net("SIM1-network", kind = "cellular"))) assertNull(ticket(network).candidate)
        val cell = net("SIM1-network", kind = "cellular")
        assertTrue(cache().remember(ticket(cell), choices.first().choice, 17, now))
        assertNull(ticket(net("SIM2-network", kind = "cellular")).candidate)
        assertNull(ticket(net("SIM1-roaming", kind = "cellular")).candidate)
        assertEquals(auto, ticket().candidate)
        assertNull(ticket(policy = "H3").candidate)
        assertNull(cache().lookup(account, net(), "H2", choices.drop(1))!!.candidate)
        val other = MasqueAccount(account.privateKeyDer, account.serverPublicKeyDer, account.ipv4, account.ipv6,
            account.server, account.port, "another-device", account.token)
        assertNull(cache().lookup(other, net(), "H2", choices)!!.candidate)
        assertNull(cache().lookup(account, MasqueNetwork.capture("1","wifi",null,true,false,listOf("gateway"))!!,
            "H2", choices))
        val raw = file.readBytes()
        for (secret in listOf(account.privateKeyDer, account.token, account.deviceId, account.serverPublicKeyDer,
            "private-wifi", "private-gateway", "SIM1-network", "handle-A")) {
            assertFalse(protection.open(raw).toString(Charsets.ISO_8859_1).contains(secret))
            assertFalse(raw.toString(Charsets.ISO_8859_1).contains(secret))
        }
        assertFalse(raw.toString(Charsets.ISO_8859_1).contains(auto.sni))
        now += MasqueStrategyCache.TTL_MS - 1
        assertEquals(auto, ticket().candidate)
        now++
        assertNull(ticket().candidate)
    }

    @Test fun atomicBoundedRecoveryAndConcurrentWriters() = runBlocking {
        val choice = choices.first().choice
        val early = ticket()
        assertTrue(cache().remember(early, choice, 11, now))
        assertFalse(cache().remember(early, choice, 15, now))
        val broken = MasqueStrategyCache(file, protection, { now }) { _, _ -> throw IOException("write") }
        assertNull(optionalCache { broken.remember(ticket(), choices[1].choice, 10, now) })
        assertEquals(11, ticket().latency)
        assertFalse(temp.root.listFiles()!!.any { it.name.endsWith(".tmp") })
        val previous = ticket()
        cache().clear()
        assertFalse(cache().remember(previous, choice, 11, now))
        assertNull(ticket().candidate)
        for (bad in listOf(ByteArray(1), ByteArray(65537), protection.seal(byteArrayOf(1,2,3)),
            file.readBytes().also { it[it.lastIndex]++ })) {
            file.writeBytes(bad)
            assertNull(ticket().candidate)
            assertTrue(cache().remember(ticket(), choice, 13, now))
            assertEquals(choice, ticket().candidate)
        }
        cache().clear()
        val empty = ticket()
        val wins = (1..8).map { async(Dispatchers.Default) { cache().remember(empty, choice, it, now) } }.awaitAll()
        assertEquals(1, wins.count { it })
        now++
        (1..64).map { async(Dispatchers.Default) {
            val key = ticket(net("network-$it"))
            assertTrue(cache().remember(key, choice, it, now))
        } }.awaitAll()
        assertNull(ticket().candidate)
        for (i in 1..64) assertEquals(i, ticket(net("network-$i")).latency)
        assertTrue(file.length() < 65536)
    }

    @Test fun onlyVerifiedResultsSurviveAndBypassIsExplicit() = runBlocking {
        suspend fun search(extended: Boolean = false, test: suspend (String) -> Int) =
            selector().run(account, choices, adaptive, extended, { net() }, test, {}, "H2").second
        val failed = runCatching { search { throw IOException() } }
        assertTrue(failed.exceptionOrNull() is MasqueFailure)
        assertFalse(file.exists())
        var count = 0
        val winner = search { if (++count == 3) 31 else throw IOException() }
        assertEquals(3, winner.attempts)
        assertTrue(winner.persisted)
        val bytes = file.readBytes()
        now++
        assertTrue(runCatching { search { throw IOException() } }.isFailure)
        assertArrayEquals(bytes, file.readBytes())
        val started = CompletableDeferred<Unit>()
        val pending = launch { search { started.complete(Unit); awaitCancellation() } }
        withTimeout(5000) { started.await() }
        pending.cancelAndJoin()
        assertArrayEquals(bytes, file.readBytes())
        var active = net()
        val changed = runCatching { selector().run(account, choices, adaptive, false, { active }, {
            active = net("replacement"); 20
        }, {}, "H2") }.exceptionOrNull()
        assertEquals(MasqueStage.NETWORK_CHANGED, (changed as MasqueFailure).stage)
        assertArrayEquals(bytes, file.readBytes())
        val hit = search { 26 }
        assertEquals("CACHE", hit.candidate.source)
        assertEquals(1, hit.attempts)
        assertEquals(now - 1, hit.previousAt)
        count = 0
        val fallback = search { if (++count == 1) throw IOException() else 41 }
        assertEquals(2, fallback.attempts)
        assertNotEquals(hit.candidate.choice, fallback.candidate.choice)
        assertEquals(fallback.candidate.choice, ticket().candidate)
        assertEquals("REGISTERED", search(true) { 42 }.candidate.source)
        assertTrue(runCatching { search { throw MasqueFailure(MasqueStage.TLS) } }.isFailure)
        assertNull(ticket().candidate)
    }

    @Test fun editorReopensAndClearDoesNotRemoveCredentials() = runBlocking {
        var registrations = 0
        var saved: MasqueAccount? = account
        val accounts = object : MasqueAccountStore {
            override fun exists() = saved != null
            override fun load() = saved
            override fun save(account: MasqueAccount) { saved = account }
            override fun clear() { saved = null }
        }
        var probes = 0
        fun editor() = WarpViewModel(::asset, this, masqueStore = accounts, strategyCache = cache(),
            strategyNetwork = { net() }, registerMasqueNetwork = { registrations++; account },
            masqueProbe = { if (++probes == 1) throw IOException() else 35 }).also { it.protocol(WarpViewModel.Protocol.MASQUE) }
        suspend fun WarpViewModel.idle() = withTimeout(10000) { state.first { !it.busy } }
        val one = editor()
        one.generate()
        assertEquals(2, one.idle().result!!.attempts)
        assertTrue(one.state.value.result!!.persisted)
        one.dispose()
        val two = editor()
        assertNotNull(two.lastMasqueCheck())
        two.generate()
        val hit = two.idle().result!!
        assertNotNull(hit.previousAt)
        assertEquals(1, hit.attempts)
        two.editConfiguration()
        two.masqueSettings(MasqueExporter.Settings(http = MasqueExporter.Http.H3))
        assertNull(two.lastMasqueCheck())
        two.masqueSettings(MasqueExporter.Settings())
        two.setMasqueReuse(false)
        assertFalse(two.idle().options.reuse)
        two.dispose()
        val three = editor()
        assertFalse(three.state.value.options.reuse)
        three.setMasqueReuse(true)
        assertTrue(three.idle().options.reuse)
        three.clearMasque()
        three.idle()
        assertNull(three.lastMasqueCheck())
        assertSame(account, saved)
        assertEquals(0, registrations)
        assertEquals(3, probes)
        three.dispose()
    }

    /** Synthetic network. Cold and warm searches use identical candidates and third-choice success. */
    @Test fun comparativeRestartCost() = runBlocking {
        val cycles = System.getenv("WG151_CYCLES")?.toInt() ?: 4
        require(cycles in 1..1000)
        val target = choices[2].choice
        val probeConfig = MasqueSelection().probeConfig(MasqueExporter.render(account, target.settings()).text)
        fun matches(config: String): Boolean {
            val node = org.json.JSONObject(config).getJSONArray("outbounds").getJSONObject(0)
            val expected = org.json.JSONObject(probeConfig).getJSONArray("outbounds").getJSONObject(0)
            return node.getString("address") == expected.getString("address") &&
                node.getInt("port") == expected.getInt("port") &&
                node.getBoolean("use_http2") == expected.getBoolean("use_http2")
        }
        var calls = 0
        var live = 0
        suspend fun search() {
            val winner = selector().run(account, choices, adaptive, false, { net() }, {
                calls++
                check(++live == 1)
                try { if (matches(it)) 39 else throw IOException() } finally { live-- }
            }, {}, "H2").second
            check(winner.persisted && winner.candidate.choice == target)
        }
        fun descriptors() = File("/proc/self/fd").list()?.size ?: -1
        fun heap(): Long {
            System.gc() // test only, outside timed selections
            return Runtime.getRuntime().run { totalMemory() - freeMemory() }
        }
        withTimeout(180000) {
            repeat(5) { cache().clear(); search(); search() }
            val warmFirst = System.getenv("WG151_FIRST") == "warm"
            for (warm in listOf(warmFirst, !warmFirst)) {
                calls = 0
                val heapBefore = heap()
                val fd = descriptors()
                var nanos = 0L
                repeat(cycles) {
                    if (!warm) cache().clear()
                    val start = System.nanoTime()
                    search()
                    nanos += System.nanoTime() - start
                }
                assertEquals(cycles * (if (warm) 1 else 3), calls)
                assertEquals(0, live)
                val after = heap()
                println("WG151,$warm,$cycles,$calls,${nanos / 1000},$heapBefore,$after,$fd,${descriptors()},${file.length()},$live")
            }
        }
    }
}
