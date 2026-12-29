package com.niefigger.hub.generator.warp

import com.niefigger.hub.generator.warp.MasqueExporter.Http
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import com.niefigger.hub.ui.generator.warp.WarpViewModel
import com.niefigger.hub.fmt.PersistentDnsPolicy
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class MasqueDiscoveryTest {
    private fun asset(name: String) = requireNotNull(javaClass.classLoader?.getResourceAsStream(name))
        .bufferedReader().use { it.readText() }
    private val raw = asset("generator/masque_endpoints.json")
    private val pool = MasquePool(raw)
    private val account = MasqueAccount.validated(MasqueKeys.generate().privateKeyDer, MasqueKeys.generate().publicKeyDer,
        "172.16.0.2", "2001:db8::2", "162.159.198.1", 443, "device-id", "secret-token")
    private val ms = MasqueExporter.Settings()
    private val policy = MasqueOptions(mode = MasqueMode.ADAPTIVE)
    private val candidates = pool.candidates(account, ms, policy)

    @Test fun inputAndPoolBoundaries() {
        for (invalid in listOf("", "{}", "{", JSONObject(raw).put("schema", 2).toString(),
            JSONObject(raw).put("shared", org.json.JSONArray()).toString(),
            JSONObject(raw).put("tcp", org.json.JSONArray().put(0)).toString(),
            JSONObject(raw).put("h2_exclude", org.json.JSONArray()).toString())) {
            assertTrue(runCatching { MasquePool(invalid) }.isFailure)
        }
        for (invalid in listOf("", "https://bad.test", "127.0.0.1", "test.", "-bad.test", "x.1", "test:443")) {
            assertTrue(runCatching { pool.names(policy.copy(names = invalid)) }.isFailure)
        }
        for (bad in listOf(policy.copy(udp = "0"), policy.copy(tcp = "65536"), policy.copy(extraH2 = "162.159.198.1:443"),
            policy.copy(extraH3 = "162.159.198.15:443"), policy.copy(extraH2 = "192.0.2.2:443"), policy.copy(budget = 16))) {
            assertTrue(runCatching { pool.validate(ms, bad) }.isFailure)
        }
        assertEquals(listOf("one.test", "two.test"), pool.names(policy.copy(names = "ONE.test,one.test two.test")))
        assertTrue(pool.defaults(MasqueRegion.RU).contains("2gis.com"))
        assertFalse(pool.defaults(MasqueRegion.GLOBAL).contains("2gis.com"))
        assertEquals("two.test", pool.roll(policy.copy(names = "one.test,two.test"), "one.test", Random(4)))
        val r = policy.copy(mode = MasqueMode.RANDOM)
        assertEquals(pool.candidates(account, ms, r, Random(78)), pool.candidates(account, ms, r, Random(78)))
    }

    @Test fun randomDoesNotReuseTcpInputForQuic() {
        for (format in listOf(MasqueExporter.Format.MIHOMO, MasqueExporter.Format.XRAY)) {
            val input = ms.copy(format = format, http = Http.H2, primary = "162.159.199.11:8443")
            val choices = (0 until 64).map { seed ->
                pool.candidates(account, input, MasqueOptions(mode = MasqueMode.RANDOM), Random(seed)).single().choice
            }
            assertTrue(choices.any { it.http == Http.H2 && it.address.ip.endsWith(".11") })
            assertTrue(choices.any { it.http == Http.H3 })
            assertFalse(choices.any { it.http == Http.H3 && it.address.ip.endsWith(".11") })
        }
    }

    @Test fun transportAndExport() {
        val all = pool.candidates(account, ms, policy.copy(tcp = "5443", udp = "445",
            extraH2 = "162.159.199.11:500,162.159.199.11:500"))
        assertEquals(all.size, all.distinctBy { it.choice }.size)
        assertEquals(Http.H3, all.first().choice.http)
        assertTrue(all.any { it.choice.address.port == 5443 && it.choice.http == Http.H2 })
        assertTrue(all.any { it.choice.address.port == 445 && it.choice.http == Http.H3 })
        assertTrue(all.any { it.choice.address.ip.endsWith(".11") })
        assertTrue(all.none { it.choice.http == Http.H2 && it.choice.address.ip.endsWith(".1") })
        for (candidate in all) {
            val choice = candidate.choice
            val out = MasqueExporter.render(account, choice.settings())
            val json = JSONObject(out.text)
            assertEquals(choice.address.ip, json.getString("address"))
            assertEquals(choice.address.port, json.getInt("port"))
            assertEquals(choice.sni, json.getJSONObject("tls").getString("server_name"))
            assertFalse(json.getJSONObject("tls").getBoolean("insecure"))
            assertEquals(account.serverPublicKeyDer, json.getJSONObject("credentials").getString("public_key"))
            if (choice.http == Http.AUTO) {
                assertEquals(choice.fallback!!.ip, json.getString("http2_address"))
                assertEquals(choice.fallback.port, json.getInt("http2_port"))
                assertFalse(choice.fallback.ip.endsWith(".1"))
            }
        }
        for (format in MasqueExporter.availableFormats) {
            val selected = ms.copy(format = format, http = Http.H3, primary = "162.159.199.2:8443", sni = "two.test")
            val text = MasqueExporter.render(account, selected).text
            for (field in listOf("162.159.199.2", "8443", "two.test")) assertTrue(field in text)
        }
    }

    @Test fun isolatedGraphFirstFailureCacheAndOneRegistration() = runBlocking {
        var registrations = 0
        var calls = 0
        var open = 0
        var network = 1
        val model = WarpViewModel(::asset, this, registerMasqueNetwork = { registrations++; account },
            networkScope = { PersistentDnsPolicy.NetworkScope(1, network.toLong(), "test0", listOf("192.0.2.53"), false, null) },
            masqueProbe = { config ->
                assertEquals(0, open++)
                try {
                    val json = JSONObject(config)
                    assertEquals("proxy", json.getJSONObject("route").getString("final"))
                    assertEquals("proxy", json.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("detour"))
                    val out = json.getJSONArray("outbounds")
                    assertEquals(1, out.length())
                    assertEquals("masque", out.getJSONObject(0).getString("type"))
                    assertFalse(config.contains("secret-token"))
                    if (++calls == 1) throw MasqueFailure(MasqueStage.CONNECT_IP)
                    35
                } finally { open-- }
            })
        model.protocol(WarpViewModel.Protocol.MASQUE)
        assertEquals(MasqueMode.ADAPTIVE, model.state.value.options.mode)
        suspend fun run(): WarpViewModel.State = withTimeout(10000) {
            model.generate()
            model.state.first { !it.busy }
        }
        val first = run()
        assertNotNull(first.output)
        assertEquals(2, first.result!!.attempts)
        assertEquals(Http.H2, first.result.candidate.choice.http)
        model.editConfiguration()
        val second = run()
        assertEquals("CACHE", second.result!!.candidate.source)
        assertEquals(3, calls)
        assertEquals(first.output!!.text, second.output!!.text)
        network++
        assertEquals("REGISTERED", run().result!!.candidate.source)
        model.clearMasque()
        assertEquals("REGISTERED", run().result!!.candidate.source)
        model.options(policy.copy(mode = MasqueMode.MANUAL))
        model.changeSni(SniMode.RANDOM)
        val manual = run()
        assertNull(manual.result!!.ms)
        assertTrue(manual.output!!.text.contains(manual.masqueSettings.sni))
        model.regenerate()
        assertNotEquals(manual.masqueSettings.sni, model.state.first { !it.busy }.masqueSettings.sni)
        assertEquals(1, registrations)
        assertEquals(5, calls)
        assertEquals(0, open)
        for (item in listOf(account.token, account.deviceId, account.privateKeyDer, account.serverPublicKeyDer))
            assertFalse(model.logsText().contains(item))
        model.dispose()
    }

    @Test fun budgetTimeoutNetworkAndBestLatency() = runBlocking {
        var count = 0
        var time = 0L
        val selector = MasqueSelection(now = { time })
        val events = mutableListOf<MasqueEvent>()
        val exhaustive = policy.copy(mode = MasqueMode.EXHAUSTIVE, budget = 4)
        val best = selector.run(account, candidates, exhaustive, false, { 1 },
            { listOf(73, 18, 52, 34)[count++] }, events::add)
        assertEquals(18, best.second.ms)
        assertEquals(4, count)
        time += 1_800_000
        assertEquals("REGISTERED", selector.run(account, candidates, policy, false, { 1 }, { 99 }, {}).second.candidate.source)
        count = 0
        val failure = runCatching { selector.run(account, candidates, policy, true, { 1 },
            { count++; throw java.io.IOException("secret-token") }, events::add) }.exceptionOrNull()
        assertEquals(15, count)
        assertEquals(MasqueStage.CONNECTION, (failure as MasqueFailure).stage)
        assertTrue(events.none { "secret-token" in it.line() })
        var network = 1
        val changed = runCatching { selector.run(account, candidates, policy, false, { network },
            { network++; 23 }, {}) }.exceptionOrNull()
        assertEquals(MasqueStage.NETWORK_CHANGED, (changed as MasqueFailure).stage)
        count = 0
        val timeout = runCatching { MasqueSelection(perAttempt = 20, totalTime = 3000).run(account, candidates,
            policy, false, { null }, { count++; awaitCancellation() }, {}) }.exceptionOrNull()
        assertEquals(6, count)
        assertEquals(MasqueStage.TIMEOUT, (timeout as MasqueFailure).stage)
        val tls = runCatching { selector.run(account, candidates, policy, false, { null },
            { throw javax.net.ssl.SSLException("secret-token") }, events::add) }.exceptionOrNull()
        assertEquals(MasqueStage.TLS, (tls as MasqueFailure).stage)
        assertTrue(events.none { "secret-token" in it.line() })
    }

    @Test fun cancelDuringSecondAttemptJoinsAndDiscardsFirstWinner() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var registrations = 0
        var live = 0
        var calls = 0
        val model = WarpViewModel(::asset, this, registerMasqueNetwork = { registrations++; account },
            networkScope = { null }, masqueProbe = {
                live++
                try {
                    if (++calls == 1) 30 else { entered.complete(Unit); awaitCancellation() }
                } finally { live-- }
            })
        model.protocol(WarpViewModel.Protocol.MASQUE)
        model.options(policy.copy(mode = MasqueMode.EXHAUSTIVE))
        model.generate()
        withTimeout(10000) { entered.await() }
        model.generate()
        model.cancel()
        val state = withTimeout(10000) { model.state.first { !it.busy } }
        assertNull(state.output)
        assertNull(state.result)
        assertEquals(0, live)
        assertEquals(2, calls)
        assertEquals(1, registrations)
        model.dispose()
    }
}
