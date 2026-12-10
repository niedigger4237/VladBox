package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import com.niefigger.hub.ui.generator.warp.WarpViewModel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    @Test fun editAndRegenerateReuseAccountWithoutNetwork() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = {
            assertEquals(WarpApi.Connection.Direct, it)
            account(++registrations)
        })
        model.generate()
        val initial = requireNotNull(idle(model).output)
        assertEquals(1, registrations)

        model.editConfiguration()
        assertNull(model.state.value.output)
        assertFalse(model.state.value.busy)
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

    @Test fun resetAllowsNewAccountAndTransportSelection() = runBlocking {
        val connections = mutableListOf<WarpApi.Connection>()
        val model = WarpViewModel(::asset, this, registerNetwork = {
            connections += it
            account(connections.size)
        })
        model.generate()
        idle(model)
        model.transport(WarpViewModel.Transport.LOCAL_PROXY)
        assertEquals(WarpViewModel.Transport.DIRECT, model.state.value.transport)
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
        model.requestResetAccount()
        assertTrue(model.state.value.resetRequested)
        model.confirmResetAccount()
        val reset = model.state.value
        assertFalse(reset.resetRequested)
        assertNull(reset.accountAddress)
        assertNull(reset.output)
        assertNull(reset.error)
        assertEquals(initial.settings, reset.settings)
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(2, registrations)
    }
}
