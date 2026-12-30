package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import com.niefigger.hub.ui.generator.warp.WarpViewModel
import com.niefigger.hub.ui.generator.common.GeneratorPreferences
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class WarpViewModelTest {
    private fun asset(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)).bufferedReader().use { it.readText() }

    private fun account(index: Int) = WarpAccount(
        "test-private-$index", "test-public-$index", "192.0.2.$index/32", "2001:db8::$index/128"
    )

    private suspend fun idle(model: WarpViewModel): WarpViewModel.State =
        withTimeout(10_000L) { model.state.first { !it.busy } }

    private class MemoryStore : WarpAccountStore {
        var cached: WarpAccount? = null
        var broken = false
        override fun exists() = cached != null || broken
        override fun load(): WarpAccount? {
            check(!broken) { "Cannot read saved WARP account" }
            return cached
        }
        override fun save(account: WarpAccount) { cached = account }
        override fun clear() { cached = null; broken = false }
    }

    private fun validAccount() = WarpAccount(
        java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 1 }),
        java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 2 }),
        "192.0.2.2", "2001:db8::2")

    private fun network(handle: Long) = com.niefigger.hub.fmt.PersistentDnsPolicy.NetworkScope(
        1, handle, "test0", listOf("192.0.2.53"), false, null)

    @Test fun toolsApplyToFutureRequestsWithoutLosingVerifiedOutputOrRegisteringAgain() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { registrations++; validAccount() },
            networkScope = { network(1) }, monotonicMs = { 1000L }, warpProbe = { 42 })
        try {
            model.transport(WarpViewModel.Transport.DIRECT)
            model.selectionMode(WarpViewModel.SelectionMode.FIRST_VERIFIED)
            model.generate()
            val before = idle(model)
            assertNotNull(before.selectedAwg)
            assertNotNull(before.output)
            val initial = GeneratorPreferences()
            val http = initial.copy(warpHttp1Only = false)
            model.applyRegistrationDefaults(http, initial)
            assertEquals(WarpViewModel.Transport.DIRECT, model.state.value.transport)
            assertEquals(before, model.state.value)
            val changed = http.copy(wg = GeneratorPreferences.Registration.LOCAL_PROXY)
            model.applyRegistrationDefaults(changed, http)
            assertEquals(before.copy(transport = WarpViewModel.Transport.LOCAL_PROXY), model.state.value)
            assertSame(before.output, model.state.value.output)
            model.regenerate()
            assertNotNull(idle(model).output)
            assertEquals(1, registrations)
        } finally { model.dispose() }
    }

    @Test fun verifiedSelectionReusesAccountAndRechecksHintThenEditsManually() = runBlocking {
        var registrations = 0
        var probes = 0
        val model = WarpViewModel(::asset, this,
            registerNetwork = { registrations++; validAccount() },
            networkScope = { network(1) }, monotonicMs = { 1000L },
            warpProbe = { probes++; 42 })
        assertEquals(WarpViewModel.SelectionMode.ADAPTIVE, model.state.value.selectionMode)
        model.selectionMode(WarpViewModel.SelectionMode.FIRST_VERIFIED)
        model.generate()
        val first = idle(model)
        assertNotNull(first.output)
        assertEquals(42, first.verifiedLatencyMs)
        val candidate = requireNotNull(first.selectedAwg)
        assertEquals(1, probes)
        model.regenerate()
        val second = idle(model)
        assertEquals(candidate, second.selectedAwg)
        assertEquals(2, probes)
        assertEquals(1, registrations)
        assertTrue(model.logs.value.any { "AWG_HINT" in it })
        model.editConfiguration()
        assertEquals(WarpViewModel.SelectionMode.FIRST_VERIFIED, model.state.value.selectionMode)
        model.selectionMode(WarpViewModel.SelectionMode.MANUAL)
        assertEquals(WarpViewModel.SelectionMode.MANUAL, model.state.value.selectionMode)
        assertNull(model.state.value.verifiedLatencyMs)
        assertEquals(candidate.endpoint, model.state.value.settings.customEndpoint)
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(2, probes)
        assertEquals(1, registrations)
    }

    @Test fun networkChangeCannotPublishVerifiedOutput() = runBlocking {
        var current = network(1)
        var probes = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { validAccount() },
            networkScope = { current }, monotonicMs = { 1000L },
            warpProbe = { probes++; current = network(2); 42 })
        model.selectionMode(WarpViewModel.SelectionMode.FIRST_VERIFIED)
        model.generate()
        val result = idle(model)
        assertNotNull(result.error)
        assertNull(result.output)
        assertNull(result.verifiedLatencyMs)
        assertNull(result.selectedAwg)
        assertEquals(1, probes)
    }

    @Test fun adaptiveInvalidSettingsStopBeforeAccountRegistration() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { registrations++; validAccount() })
        model.settings(model.state.value.settings.copy(ipv6 = false))
        model.selectionMode(WarpViewModel.SelectionMode.ADAPTIVE)
        model.generate()
        assertNotNull(idle(model).error)
        assertEquals(0, registrations)
    }

    @Test fun persistentReuseIsOptInAndRestoresAcrossSessions() = runBlocking {
        val store = MemoryStore()
        var calls = 0
        fun model() = WarpViewModel(::asset, this, registerNetwork = { account(++calls) }, accountStore = store)
        val first = model()
        assertFalse(first.state.value.rememberAccount)
        first.rememberAccount(true)
        first.generate()
        assertNotNull(idle(first).output)
        assertNotNull(store.cached)
        first.dispose()
        val second = model()
        assertTrue(second.state.value.rememberAccount)
        second.generate()
        assertTrue(requireNotNull(idle(second).output).text.contains("test-private-1"))
        assertEquals(1, calls)
        second.requestResetAccount()
        second.confirmResetAccount()
        assertNull(store.cached)
        second.generate()
        assertTrue(requireNotNull(idle(second).output).text.contains("test-private-2"))
        assertEquals(2, calls)
        second.rememberAccount(false)
        assertNull(store.cached)
        second.dispose()
    }

    @Test fun corruptedCacheDoesNotSilentlyRegister() = runBlocking {
        val store = MemoryStore().apply { broken = true }
        var calls = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++calls) }, accountStore = store)
        model.generate()
        assertNotNull(idle(model).error)
        assertEquals(0, calls)
        model.rememberAccount(false)
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(1, calls)
        assertNull(store.cached)
    }

    @Test fun exhaustedAwgProbesAreRedactedAndDoNotReregister() = runBlocking {
        var registrations = 0
        var calls = 0
        val keys = List(2) { n ->
            java.util.Base64.getEncoder().encodeToString(ByteArray(32) { (it + n + 1).toByte() })
        }
        val model = WarpViewModel(::asset, this, networkScope = { null }, registerNetwork = {
            registrations++
            WarpAccount(keys[0], keys[1], "192.0.2.2", "2001:db8::2")
        }, warpProbe = {
            if (++calls <= 16) throw java.net.UnknownHostException("secret ${keys[0]}")
            29
        })
        model.generate()
        assertNull(idle(model).output)
        assertEquals(16, calls)
        val logs = model.logsText()
        assertEquals(16, logs.lineSequence().count { " AWG_REJECTED " in it && "stage=PROBE code=DNS" in it })
        assertFalse("secret" in logs || keys[0] in logs || "INVALID_INPUT" in logs)
        model.generate()
        assertEquals(29, idle(model).verifiedLatencyMs)
        assertEquals(1, registrations)
        model.dispose()
    }

    @Test fun explicitTransportSurvivesEndpointRetryAndSharesEnrollment() = runBlocking {
        val api = MasqueApiFixture()
        val seen = mutableListOf<MasqueExporter.Http>()
        val h2 = MasqueExporter.Http.H2
        val h3 = MasqueExporter.Http.H3
        val auto = MasqueExporter.Http.AUTO
        val model = WarpViewModel(::asset, this, registerMasqueNetwork = api::register, strategyNetwork = { null },
            masqueProbe = { raw ->
                val node = org.json.JSONObject(raw).getJSONArray("outbounds").getJSONObject(0)
                assertEquals(api.peer, node.getJSONObject("credentials").getString("public_key"))
                seen += when {
                    node.getBoolean("use_http2") -> h2
                    node.optBoolean("auto_http2") -> auto
                    else -> h3
                }
                if (seen.size == 1) throw MasqueFailure(MasqueStage.CONNECTION)
                val major = if (seen.last() == h2) 2 else 3
                kotlinx.coroutines.currentCoroutineContext()[MasqueTrace]!!.accept("2,$major" + ",0".repeat(13))
                31
            })
        model.protocol(WarpViewModel.Protocol.MASQUE)
        for (http in listOf(h2, h3, auto, h2)) {
            model.masqueSettings(MasqueExporter.Settings(http = http), selectHttp = true)
            model.generate()
            val state = idle(model)
            assertNull(state.error)
            assertEquals(http, state.result?.candidate?.choice?.http)
            assertEquals(if (http == h2) "MASQUE H2" else "MASQUE H3", state.result?.observed)
            model.editConfiguration()
        }
        assertEquals(listOf(h2, h2, h3, auto, h2), seen)
        assertEquals(listOf("GET", "POST", "PATCH"), api.methods)
        model.dispose()
    }

    private class MemoryMasqueStore : MasqueAccountStore {
        var cached: MasqueAccount? = null
        var saves = 0
        override fun exists() = cached != null
        override fun load() = cached
        override fun save(account: MasqueAccount) { cached = account; saves++ }
        override fun clear() { cached = null }
    }

    @Test fun masqueRegistrationCompletesAndSavesBeforeEndpointSearchAndReopening() = runBlocking {
        val api = MasqueApiFixture()
        val store = MemoryMasqueStore()
        var probes = 0
        repeat(2) { iteration ->
            val model = WarpViewModel(::asset, this, masqueStore = store, initialRememberMasque = true,
                registerMasqueNetwork = api::register, strategyNetwork = { null },
                masqueProbe = {
                    assertEquals(1, store.saves)
                    assertTrue(store.exists())
                    probes++
                    if (probes == 1) throw java.io.IOException("unavailable")
                    17
                })
            model.protocol(WarpViewModel.Protocol.MASQUE)
            model.findMasque(extended = false)
            val result = idle(model)
            assertNull(result.error)
            assertNotNull(result.output)
            assertEquals(17, result.result?.ms)
            val logs = model.logsText()
            if (iteration == 0) {
                assertTrue(logs.contains(" REGISTERED "))
                assertTrue(logs.indexOf(" REGISTERED ") < logs.indexOf(" RENDER "))
            } else assertTrue(logs.contains(" CACHE_HIT "))
            assertFalse(logs.contains("secret") || logs.contains(requireNotNull(store.cached).privateKeyDer))
            model.dispose()
        }
        assertEquals(3, probes)
        assertEquals(1, store.saves)
        assertEquals(listOf("GET", "POST", "PATCH"), api.methods)
    }

    @Test fun masqueFailureShowsStageAndActualRouteAndNeverStartsEndpointSearch() = runBlocking {
        for (mode in listOf(WarpViewModel.Transport.AUTO, WarpViewModel.Transport.DIRECT,
            WarpViewModel.Transport.LOCAL_PROXY)) {
            val api = MasqueApiFixture()
            api.reply = { if (it.method == "PATCH") api.response(it, 403) else api.success(it) }
            val store = MemoryMasqueStore()
            val model = WarpViewModel(::asset, this, masqueStore = store, initialRememberMasque = true,
                registerMasqueNetwork = api::register, strategyNetwork = { null },
                masqueProbe = { throw AssertionError("Probe before enrollment") })
            model.protocol(WarpViewModel.Protocol.MASQUE)
            model.transport(mode)
            if (mode == WarpViewModel.Transport.AUTO) model.generate() else model.findMasque(false)
            val state = idle(model)
            assertNull(state.output)
            assertFalse(store.exists())
            val message = requireNotNull(state.error)
            val route = if (mode == WarpViewModel.Transport.LOCAL_PROXY) "LOCAL_PROXY" else "DIRECT"
            val logs = model.logsText()
            val failure = logs.lineSequence().single { it.contains(" FAILED ") }
            for (field in listOf("PATCH", route, WarpApiHosts.ordered.first(), "403")) {
                assertTrue(message.contains(field))
                assertTrue(failure.contains(field))
            }
            assertTrue(failure.contains("code=HTTP"))
            assertFalse(logs.contains(" REGISTERED ") || logs.contains(" RENDER "))
            assertFalse((logs + message).contains("secret"))
            model.dispose()
        }
    }

    @Test fun masqueAndWireGuardAccountsRemainIndependent() = runBlocking {
        var wgCalls = 0
        var masqueCalls = 0
        val keys = MasqueKeys.generate()
        val peer = MasqueKeys.generate()
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++wgCalls) },
            registerMasqueNetwork = {
                masqueCalls++
                MasqueAccount.validated(keys.privateKeyDer, peer.publicKeyDer,
                    "172.16.0.2", "2001:db8::2", "162.159.198.2", 443, "device-id", "token")
            })
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        model.protocol(WarpViewModel.Protocol.MASQUE)
        assertNull(model.state.value.output)
        assertEquals(MasqueExporter.Format.NF_CORE, model.state.value.masqueSettings.format)
        assertEquals(MasqueExporter.Http.H2, model.state.value.masqueSettings.http)
        model.generate()
        val defaultOutput = requireNotNull(idle(model).output)
        assertEquals("warp-masque-h2-nf-core.json", defaultOutput.fileName)
        assertTrue(defaultOutput.text.contains(keys.privateKeyDer))
        model.masqueSettings(MasqueExporter.Settings(MasqueExporter.Format.XRAY, MasqueExporter.Http.H2))
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains(keys.privateKeyDer))
        assertEquals(1, masqueCalls)
        for (http in MasqueExporter.Http.entries) {
            model.masqueSettings(MasqueExporter.Settings(MasqueExporter.Format.NF_CORE, http, sni = "example.com"))
            model.generate()
            val output = requireNotNull(idle(model).output)
            assertTrue(output.text.contains(keys.privateKeyDer))
            assertFalse(output.text.contains("device-id"))
            assertTrue(output.text.contains("example.com"))
        }
        assertEquals(1, masqueCalls)
        model.protocol(WarpViewModel.Protocol.WIREGUARD)
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        assertEquals(1, wgCalls)
        model.protocol(WarpViewModel.Protocol.MASQUE)
        model.requestResetAccount()
        model.confirmResetAccount()
        model.protocol(WarpViewModel.Protocol.WIREGUARD)
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        assertEquals(1, wgCalls)
    }

    @Test fun editAndRegenerateReuseAccountWithoutNetwork() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = {
            assertEquals(WarpApi.Connection.Direct, it)
            account(++registrations)
        })
        model.generate()
        val initial = requireNotNull(idle(model).output)
        assertEquals(1, registrations)
        assertFalse(initial.previewText().contains("test-private-1"))
        assertTrue(initial.previewText().contains("<hidden>"))
        assertEquals(initial.text, initial.previewText(true))

        model.editConfiguration()
        assertNull(model.state.value.output)
        assertFalse(model.state.value.busy)
        val resolved = model.state.value.settings
        assertEquals(WarpPresets.EndpointMode.CUSTOM, resolved.endpointMode)
        assertTrue(initial.text.contains("Endpoint = ${resolved.customEndpoint}"))
        assertTrue(resolved.i.first().isNotBlank())
        assertTrue(initial.text.contains("I1 = ${resolved.i.first()}"))
        assertTrue(resolved.junkOverrides.isNotEmpty())
        model.generate()
        assertEquals(initial.text, requireNotNull(idle(model).output).text)
        model.editConfiguration()
        model.settings(model.state.value.settings.copy(mtu = 1400))
        assertFalse(model.state.value.busy)
        assertNull(model.state.value.output)
        model.generate()
        val edited = requireNotNull(idle(model).output)
        assertEquals(initial.fileName, edited.fileName)
        assertTrue(edited.text.contains("MTU = 1400"))
        assertTrue(edited.text.contains("PrivateKey = test-private-1"))

        model.regenerate()
        assertTrue(requireNotNull(idle(model).output).text.contains("PrivateKey = test-private-1"))
        assertEquals(1, registrations)

        model.editConfiguration()
        model.settings(model.state.value.settings.copy(format = WarpGenerator.Format.XRAY))
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        assertEquals(1, registrations)
    }

    @Test fun regenerateKeepsExplicitEndpointAndReusesAccountAfterEditing() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.generate()
        idle(model)
        model.editConfiguration()
        val explicit = "192.0.2.10:443"
        model.settings(model.state.value.settings.copy(customEndpoint = explicit))
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("Endpoint = $explicit"))
        model.editConfiguration()
        model.generate()
        idle(model)
        model.regenerate()
        assertTrue(requireNotNull(idle(model).output).text.contains("Endpoint = $explicit"))
        assertEquals(1, registrations)
    }

    @Test fun resetAllowsNewAccountAndTransportSelection() = runBlocking {
        val connections = mutableListOf<WarpApi.Connection>()
        val model = WarpViewModel(::asset, this, registerNetwork = {
            connections += it
            account(connections.size)
        })
        model.generate()
        idle(model)
        model.transport(WarpViewModel.Transport.LOCAL_PROXY)
        assertEquals(WarpViewModel.Transport.AUTO, model.state.value.transport)
        model.requestResetAccount()
        model.confirmResetAccount()
        assertNull(model.state.value.accountAddress)
        assertNull(model.state.value.output)
        model.transport(WarpViewModel.Transport.LOCAL_PROXY)
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("PrivateKey = test-private-2"))
        assertEquals(listOf(WarpApi.Connection.Direct, WarpApi.Connection.LocalProxy), connections)
    }

    @Test fun invalidSettingsNeverRegisterAnAccount() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.settings(model.state.value.settings.copy(mtu = 0))
        model.generate()
        val failed = idle(model)
        assertNotNull(failed.error)
        assertNull(failed.accountAddress)
        assertNull(failed.output)
        assertEquals(0, registrations)
        model.settings(failed.settings.copy(mtu = 1280))
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(1, registrations)
        model.editConfiguration()
        model.settings(model.state.value.settings.copy(mtu = 0))
        model.generate()
        val invalidEdit = idle(model)
        assertNotNull(invalidEdit.error)
        assertNotNull(invalidEdit.accountAddress)
        assertNull(invalidEdit.output)
        assertEquals(1, registrations)
        model.settings(invalidEdit.settings.copy(mtu = 1400))
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(1, registrations)
    }

    @Test fun automaticUsesDirectFirstAndFallsBackOnlyOnExhaustedPreflight() = runBlocking {
        val events = mutableListOf<String>()
        val model = WarpViewModel(::asset, this, registerDpi = {
            events += "dpi"
            account(1)
        }, registerNetwork = {
            assertEquals(WarpApi.Connection.Direct, it)
            events += "direct"
            throw WarpApiHosts.PreflightUnavailable(java.net.SocketTimeoutException())
        })
        assertEquals(WarpViewModel.Transport.AUTO, model.state.value.transport)
        model.generate()
        assertNotNull(idle(model).output)
        model.regenerate()
        assertNotNull(idle(model).output)
        assertEquals(listOf("direct", "dpi"), events)
    }

    @Test fun automaticDirectSuccessNeverStartsDpi() = runBlocking {
        var dpi = 0
        val model = WarpViewModel(::asset, this, registerDpi = { dpi++; account(2) },
            registerNetwork = { account(1) })
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        assertEquals(0, dpi)
    }

    @Test fun automaticDoesNotFallbackAfterHttpCertificateOrRegistrationFailure() = runBlocking {
        for (failure in listOf(java.io.IOException("POST response lost"),
            WarpRateLimited(60000), IllegalStateException("HTTP 403"),
            javax.net.ssl.SSLHandshakeException("Certificate invalid"))) {
            var dpi = 0
            val model = WarpViewModel(::asset, this, registerDpi = { dpi++; account(1) },
                registerNetwork = { throw failure })
            model.generate()
            val result = idle(model)
            assertNotNull(result.error)
            assertNull(result.output)
            assertEquals(0, dpi)
        }
    }

    @Test fun manualDirectAndAutomaticWithoutDpiDoNotStartFallback() = runBlocking {
        var dpi = 0
        val direct = WarpViewModel(::asset, this, registerDpi = { dpi++; account(1) },
            registerNetwork = { throw WarpApiHosts.PreflightUnavailable(null) })
        direct.transport(WarpViewModel.Transport.DIRECT)
        direct.generate()
        assertNotNull(idle(direct).error)
        assertEquals(0, dpi)
        val noDpi = WarpViewModel(::asset, this,
            registerNetwork = { throw WarpApiHosts.PreflightUnavailable(null) })
        assertFalse(WarpViewModel.Transport.BYEDPI in noDpi.availableTransports)
        noDpi.generate()
        assertNotNull(idle(noDpi).error)
    }

    @Test fun cancelledAutomaticDoesNotStartDpi() = runBlocking {
        var dpi = 0
        val model = WarpViewModel(::asset, this, registerDpi = { dpi++; account(1) },
            registerNetwork = { awaitCancellation() })
        model.generate()
        assertTrue(model.state.value.busy)
        model.cancel()
        assertNull(idle(model).output)
        assertEquals(0, dpi)
    }

    @Test fun dpiRegistrationIsReused() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerDpi = { account(++registrations) },
            registerNetwork = { error("Unexpected direct registration") })
        model.transport(WarpViewModel.Transport.BYEDPI)
        model.generate()
        assertNotNull(idle(model).output)
        model.regenerate()
        assertNotNull(idle(model).output)
        assertEquals(1, registrations)
    }

    @Test fun cancelledRegistrationCanBeStartedAgain() = runBlocking {
        var attempts = 0
        val model = WarpViewModel(::asset, this, registerNetwork = {
            if (++attempts == 1) awaitCancellation()
            account(1)
        })
        model.generate()
        assertTrue(model.state.value.busy)
        model.generate()
        assertEquals(1, attempts)
        model.cancel()
        val cancelled = idle(model)
        assertNull(cancelled.accountAddress)
        assertNull(cancelled.output)
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(2, attempts)
    }
    @Test fun editingAwg1BothWaysKeepsAccountAndEndpoint() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.settings(model.state.value.settings.copy(
            noJunk = false, junkOverrides = mapOf("jc" to "9", "jmin" to "20", "jmax" to "80"),
            paddingHeaders = mapOf("s1" to "12", "h1" to "100-199"),
            i = listOf("<b 0xaabb>", "", "", "", "<t>")))
        model.generate()
        val first = requireNotNull(idle(model).output)
        val keys = setOf("Jc", "Jmin", "Jmax") +
            (1..4).map { "S$it" } + (1..4).map { "H$it" }
        fun junk(text: String) = text.lineSequence().map { it.substringBefore('=').trim() }
            .filter { it in keys }.toSet()
        fun unchanged(text: String) = text.lineSequence().filter {
            it.substringBefore('=').trim() !in keys
        }.toList()
        assertEquals(keys, junk(first.text))

        model.editConfiguration()
        model.settings(model.state.value.settings.copy(noJunk = true))
        model.generate()
        val disabled = requireNotNull(idle(model).output)
        assertEquals(first.fileName, disabled.fileName)
        assertTrue(junk(disabled.text).isEmpty())
        assertEquals(unchanged(first.text), unchanged(disabled.text))

        model.editConfiguration()
        model.settings(model.state.value.settings.copy(noJunk = false))
        model.generate()
        val restored = requireNotNull(idle(model).output)
        assertEquals(first.fileName, restored.fileName)
        assertEquals(first.text, restored.text)
        assertEquals(1, registrations)
    }

    @Test fun disposeClearsAccountAndRejectsNewOperations() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.generate()
        assertNotNull(idle(model).output)
        model.dispose()
        assertEquals(WarpViewModel.State(), model.state.value)
        model.generate()
        model.regenerate()
        model.settings(model.state.value.settings.copy(mtu = 1400))
        model.transport(WarpViewModel.Transport.LOCAL_PROXY)
        assertEquals(WarpViewModel.State(), model.state.value)
        assertEquals(1, registrations)
    }

    @Test fun disposeDuringRegistrationRejectsLateAccount() = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val model = WarpViewModel(::asset, this, registerNetwork = {
            // Simulate a provider that completes after cancellation.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
            account(1)
        })
        model.generate()
        assertTrue(model.state.value.busy)
        model.dispose()
        gate.complete(Unit)
        kotlinx.coroutines.yield()
        assertEquals(WarpViewModel.State(), model.state.value)
    }

    @Test fun initialAwg1EnabledAndExternalEditActionsFollowAccountLifecycle() = runBlocking {
        val model = WarpViewModel(::asset, this, registerNetwork = { account(1) })
        assertFalse(model.state.value.settings.noJunk)
        assertFalse(model.state.value.canShowEditActions)
        model.generate()
        val generated = idle(model)
        val output = requireNotNull(generated.output)
        val expected = setOf("Jc", "Jmin", "Jmax") + (1..4).map { "S$it" } + (1..4).map { "H$it" }
        val present = output.text.lineSequence().map { it.substringBefore('=').trim() }
            .filter { it in expected }.toSet()
        assertEquals(expected, present)
        assertFalse(generated.canShowEditActions)
        model.editConfiguration()
        assertTrue(model.state.value.canShowEditActions)
        model.generate()
        assertEquals(output.text, requireNotNull(idle(model).output).text)
        model.editConfiguration()
        model.requestResetAccount()
        model.confirmResetAccount()
        assertFalse(model.state.value.canShowEditActions)
    }

    @Test fun resetConfirmationPreservesAccountUntilConfirmed() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.requestResetAccount()
        assertFalse(model.state.value.resetRequested)
        model.settings(model.state.value.settings.copy(mtu = 1400))
        model.generate()
        val initial = idle(model)
        assertNotNull(initial.output)
        model.confirmResetAccount()
        assertEquals(initial, model.state.value)
        model.requestResetAccount()
        assertTrue(model.state.value.resetRequested)
        assertSame(initial.output, model.state.value.output)
        model.generate()
        model.regenerate()
        assertFalse(model.state.value.busy)
        assertEquals(1, registrations)
        model.dismissResetAccount()
        assertEquals(initial, model.state.value)
        model.editConfiguration()
        val editorSettings = model.state.value.settings
        assertEquals(WarpPresets.EndpointMode.CUSTOM, editorSettings.endpointMode)
        assertTrue(requireNotNull(initial.output).text.contains("Endpoint = ${editorSettings.customEndpoint}"))
        model.requestResetAccount()
        assertTrue(model.state.value.resetRequested)
        model.confirmResetAccount()
        val reset = model.state.value
        assertFalse(reset.resetRequested)
        assertNull(reset.accountAddress)
        assertNull(reset.output)
        assertNull(reset.error)
        // Reset removes account credentials, not the now-materialized editor values.
        assertEquals(editorSettings, reset.settings)
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(2, registrations)
    }

    @Test fun automaticAwgCanVerifyAndReuseDeviceAfter404() = runBlocking {
        val api = MasqueApiFixture()
        val peer = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
        val response = """{"id":"device-secret","token":"token-secret","config":{
            "peers":[{"public_key":"$peer"}],"interface":{"addresses":{"v4":"192.0.2.2","v6":"2001:db8::2"}}}}"""
        api.reply = {
            if (it.method == "GET") api.response(it, 404)
            else api.response(it, 200, response.toResponseBody())
        }
        val model = WarpViewModel(::asset, this, registerDpi = { throw AssertionError("unexpected fallback") },
            registerNetwork = { WarpApi.register(it, baseClient = api.client, limits = api.limit) },
            networkScope = { network(1) }, monotonicMs = { 1000L }, warpProbe = { 21 })
        model.generate()
        assertNotNull(idle(model).selectedAwg)
        model.regenerate()
        assertNotNull(idle(model).output)
        assertEquals(listOf("GET", "POST"), api.methods)
        val logs = model.logsText()
        assertTrue(logs.contains("stage=GET phase=HTTP"))
        assertTrue(logs.contains("stage=POST phase=ADDRESSES"))
        assertTrue(logs.contains(" REGISTERED ") && logs.contains(" AWG_VERIFIED "))
        assertFalse(logs.contains("secret") || logs.contains(peer))
        model.dispose()
    }

    @Test fun apiHttpIsPinnedBeforeRegistrationAndIndependentOfTheTunnel() = runBlocking {
        val observed = mutableListOf<WarpRegistrationHttp?>()
        val model = WarpViewModel(::asset, this, registerNetwork = {
            observed += kotlinx.coroutines.currentCoroutineContext()[WarpRegistrationHttp]
            throw java.net.SocketTimeoutException()
        }, registerMasqueNetwork = {
            observed += kotlinx.coroutines.currentCoroutineContext()[WarpRegistrationHttp]
            throw java.net.SocketTimeoutException()
        })
        model.generate()
        assertNotNull(idle(model).error)
        model.protocol(WarpViewModel.Protocol.MASQUE)
        val tunnel = model.state.value.masqueSettings.http
        model.applyRegistrationDefaults(GeneratorPreferences(warpHttp1Only = false))
        model.generate()
        assertNotNull(idle(model).error)
        assertEquals(tunnel, model.state.value.masqueSettings.http)
        assertEquals(listOf(WarpRegistrationHttp.HTTP_1_1, WarpRegistrationHttp.NEGOTIATE), observed)
        model.dispose()
    }

    @Test fun wireGuardReportsStatusAndNeverFallsBackOnPostOrHttpErrors() = runBlocking {
        for (stage in listOf("GET", "POST")) {
            val api = MasqueApiFixture()
            api.reply = { if (it.method == stage) api.response(it, 403) else api.success(it) }
            val model = WarpViewModel(::asset, this, registerDpi = { throw AssertionError("unexpected fallback") },
                registerNetwork = { WarpApi.register(it, baseClient = api.client, limits = api.limit) })
            model.generate()
            val message = requireNotNull(idle(model).error)
            val logs = model.logsText()
            val failure = logs.lineSequence().single { it.contains(" FAILED ") }
            for (expected in listOf("protocol=WIREGUARD", "transport=AUTO", "via=DIRECT", "stage=$stage",
                "api=" + WarpApiHosts.ordered.first(), "status=403", "phase=HTTP", "code=HTTP", "elapsed_ms=")) {
                assertTrue(failure.contains(expected))
            }
            assertTrue(message.contains(stage) && message.contains("HTTP 403"))
            assertFalse((message + logs).contains("secret"))
            assertEquals(if (stage == "POST") listOf("GET", "POST") else listOf("GET"), api.methods)
            model.dispose()
        }
    }

    @Test fun wireGuardValidatesReturnedCredentialsBeforeAwgAndSanitizesFailures() = runBlocking {
        val api = MasqueApiFixture()
        api.reply = {
            if (it.method == "GET") api.response(it, 404) else
                api.response(it, 200, """{"id":"device-secret","token":"bad secret"}""".toResponseBody())
        }
        val model = WarpViewModel(::asset, this, registerNetwork = {
            WarpApi.register(it, baseClient = api.client, limits = api.limit)
        }, networkScope = { null }, warpProbe = { throw AssertionError("probe before registration") })
        model.generate()
        val message = requireNotNull(idle(model).error)
        val logs = model.logsText()
        assertTrue(logs.contains("WIREGUARD_REGISTRATION protocol=WIREGUARD transport=AUTO stage=GET"))
        assertTrue(logs.contains("status=404"))
        assertTrue(logs.contains("stage=POST phase=CREDENTIALS"))
        assertTrue(logs.contains("status=200 code=INVALID_CREDENTIALS"))
        assertTrue(logs.contains("api_http=http/1.1"))
        assertTrue(logs.contains("expected_bytes=") && logs.contains("received_bytes="))
        assertFalse(logs.contains(" REGISTERED ") || logs.contains(" AWG_ATTEMPT "))
        assertFalse((message + logs).contains("secret"))
        assertEquals(listOf("GET", "POST"), api.methods)
        model.dispose()
    }

    @Test fun diagnosticLogRetainsFailureAndSuccessWithoutSecrets() = runBlocking {
        var calls = 0
        val model = WarpViewModel(::asset, this, registerNetwork = {
            if (++calls == 1) throw java.net.SocketTimeoutException("secret-token")
            account(calls)
        })
        model.generate()
        assertNotNull(idle(model).error)
        model.generate()
        assertNotNull(idle(model).output)
        model.generate()
        assertNotNull(idle(model).output)
        val log = model.logsText()
        assertTrue(log.contains("FAILED"))
        assertTrue(log.contains("code=TIMEOUT"))
        assertTrue(log.contains("REGISTERED"))
        assertTrue(log.contains("SUCCESS"))
        assertTrue(log.contains("SESSION_REUSE"))
        assertFalse(log.contains("secret-token"))
        assertFalse(log.contains("test-private"))
        assertFalse(log.contains("192.0.2."))
        model.clearLogs()
        assertTrue(model.logs.value.isEmpty())
    }

}
