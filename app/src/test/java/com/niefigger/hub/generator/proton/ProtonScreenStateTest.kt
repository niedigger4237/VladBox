package com.niefigger.hub.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.proton.ProtonTcpEndpointLookup
import com.niefigger.hub.config.wireguard.proton.ProtonEndpointCatalog
import com.niefigger.hub.ui.generator.proton.ProtonScreenState
import com.niefigger.hub.config.wireguard.ProtonConfExporter
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

class ProtonScreenStateTest {
    private fun catalogFixture() = listOf(ProtonEndpointCatalog.Record(
        "192.0.2.1", "CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg=", true, emptyMap()))

    @Test fun catalogImportIsSeparateAndCancelledTokensCannotPublish() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val sources = listOf(ProtonParser.Source("test.conf", "test"))
        state.updateSources(sources)
        val old = requireNotNull(state.beginImport(catalogMode = true))
        assertTrue(state.isCatalogImport(old))
        assertFalse(state.publishImport(old, sources))
        state.cancelImport()
        assertFalse(state.publishCatalog(old, catalogFixture()))
        val fresh = requireNotNull(state.beginImport(catalogMode = true))
        assertTrue(state.publishCatalog(fresh, catalogFixture()))
        assertEquals(sources, state.sources)
        assertEquals(catalogFixture(), state.catalog)
        assertFalse(state.busy)
    }

    @Test fun nativeModeRequiresCatalogAndValidPort() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val source = ProtonParser.Source("test.conf", "test")
        state.updateSources(listOf(source))
        assertTrue(state.canConvert)
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.STEALTH)
        assertFalse(state.canConvert)
        assertTrue(state.publishCatalog(requireNotNull(state.beginImport(catalogMode = true)), catalogFixture()))
        assertTrue(state.canConvert)
        state.changeNativePort("65536")
        assertFalse(state.canConvert)
        state.changeNativePort("443")
        assertTrue(state.canConvert)
        state.updateSources(listOf(source, source.copy(name = "second.conf")))
        assertTrue(state.canConvert)
        state.selectNativeTransport(null)
        assertTrue(state.canConvert)
    }

    @Test fun s14ManualEndpointEnablesConversionWithoutCatalog() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val source = ProtonParser.Source("fixture.conf", "synthetic")
        state.updateSources(listOf(source))
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.TCP_BYEDPI)
        assertTrue(state.manualTcpMode)
        assertFalse(state.canConvert)
        state.changeNativeHost("192.0.2.20")
        assertFalse(state.canConvert)
        state.changeNativePort("443")
        assertTrue(state.canConvert)
        state.changeNativeHost("::")
        assertFalse(state.canConvert)
        state.changeNativeHost("[2001:db8::20]")
        state.changeNativePort("65536")
        assertFalse(state.canConvert)
        state.changeNativePort("8443")
        assertTrue(state.canConvert)
        state.updateSources(listOf(source, source.copy(name = "second.conf")))
        assertFalse(state.canConvert)
        state.updateSources(listOf(source))
        assertTrue(state.canConvert)
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.TCP)
        assertFalse(state.canConvert)
        assertEquals("", state.nativeHost)
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.TCP_BYEDPI)
        state.changeNativeHost("192.0.2.20")
        state.changeNativePort("443")
        state.reset()
        assertEquals("", state.nativeHost)
        assertEquals("", state.nativePort)
    }

    @Test fun s14OfficialLookupFillsOnlyMatchedFieldsAndChecksPortChoice() = runBlocking {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val source = ProtonParser.Source("fixture.conf", """
            [Interface]
            PrivateKey = BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=
            Address = 10.2.0.2/32
            [Peer]
            PublicKey = CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg=
            AllowedIPs = 0.0.0.0/0
            Endpoint = 192.0.2.1:51820
        """.trimIndent())
        state.updateSources(listOf(source))
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.TCP_BYEDPI)
        assertTrue(state.canLookupTcp)
        state.findTcpEndpoint(this) { host, peer ->
            assertEquals("192.0.2.1", host)
            assertEquals("CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg=", peer)
            ProtonTcpEndpointLookup.Result(ProtonTcpEndpointLookup.Status.FOUND, "198.51.100.20", listOf(443, 8443),
                trace = listOf(ProtonTcpEndpointLookup.Trace(ProtonTcpEndpointLookup.Stage.GUEST,
                    ProtonTcpEndpointLookup.ApiHost.PRIMARY, http = 200)))
        }
        kotlinx.coroutines.withTimeout(5000) { while (state.busy) yield() }
        assertEquals("198.51.100.20", state.nativeHost)
        assertTrue(state.diagnosticsText().contains("TCP_LOOKUP stage=GUEST host=PRIMARY kind=OK http=200"))
        assertFalse(state.diagnosticsText().contains("198.51.100.20"))
        assertEquals("", state.nativePort)
        assertFalse(state.canConvert)
        state.changeNativePort("444")
        assertFalse(state.canConvert)
        state.changeNativePort("8443")
        assertTrue(state.canConvert)
        state.updateSources(listOf(source.copy(name = "other.conf")))
        assertEquals("", state.nativeHost)
        assertFalse(state.canConvert)
        state.findTcpEndpoint(this) { _, _ ->
            ProtonTcpEndpointLookup.Result(ProtonTcpEndpointLookup.Status.FOUND, "198.51.100.20", listOf(8443))
        }
        kotlinx.coroutines.withTimeout(5000) { while (state.busy) yield() }
        assertEquals("8443", state.nativePort)
        assertTrue(state.canConvert)
        state.convert(this)
        kotlinx.coroutines.withTimeout(5000) { while (state.busy) yield() }
        val output = requireNotNull(state.result).outputs.single().text
        val peer = org.json.JSONObject(output).getJSONArray("endpoints").getJSONObject(0).getJSONArray("peers").getJSONObject(0)
        assertEquals("198.51.100.20", peer.getString("address"))
        assertEquals(8443, peer.getInt("port"))
    }

    @Test fun s14ConvertActionProducesManualJsonWithoutCatalog() = runBlocking {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val source = ProtonParser.Source("fixture.conf", """
            [Interface]
            PrivateKey = BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=
            Address = 10.2.0.2/32
            [Peer]
            PublicKey = CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg=
            AllowedIPs = 0.0.0.0/0
            Endpoint = 192.0.2.1:51820
        """.trimIndent())
        state.updateSources(listOf(source))
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.TCP_BYEDPI)
        state.changeNativeHost("198.51.100.20")
        state.changeNativePort("443")
        assertTrue(state.canConvert)
        state.convert(this)
        kotlinx.coroutines.withTimeout(5000) { while (state.busy) yield() }
        val batch = requireNotNull(state.result)
        assertTrue(batch.errors.isEmpty())
        val endpoint = org.json.JSONObject(batch.outputs.single().text).getJSONArray("endpoints").getJSONObject(0)
        assertEquals("proton_tcp_byedpi", endpoint.getString("transport"))
        val peer = endpoint.getJSONArray("peers").getJSONObject(0)
        assertEquals("198.51.100.20", peer.getString("address"))
        assertEquals(443, peer.getInt("port"))
    }

    @Test fun resetClearsNativeSessionAndRejectsLateCatalog() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.TCP)
        state.changeNativePort("443")
        assertTrue(state.publishCatalog(requireNotNull(state.beginImport(catalogMode = true)), catalogFixture()))
        val late = requireNotNull(state.beginImport(catalogMode = true))
        state.reset()
        assertFalse(state.publishCatalog(late, catalogFixture()))
        assertTrue(state.catalog.isEmpty())
        assertNull(state.nativeTransport)
        assertEquals("", state.nativePort)
        assertFalse(state.busy)
    }

    @Test fun retainedStateKeepsSettingsAndCompletedResultUntilReset() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val sources = listOf(ProtonParser.Source("test.conf", "test"))
        state.updateSources(sources)
        state.advanced = true
        state.change(state.options.copy(noJunk = true))
        val batch = ProtonStructuredExporter.Batch(listOf(ProtonConfExporter.Output("test.conf", "output")), emptyList())
        state.publish(state.beginConversion(), batch)
        state.updateSources(sources.toList())
        assertSame(batch, state.result)
        assertTrue(state.options.noJunk)
        assertTrue(state.advanced)
        state.reset()
        assertTrue(state.sources.isEmpty())
        assertNull(state.result)
        assertTrue(state.options.noJunk)
    }

    @Test fun staleConversionCannotPublishAfterSourceOrOptionChanges() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        state.updateSources(listOf(ProtonParser.Source("first.conf", "first")))
        val old = state.beginConversion()
        state.updateSources(listOf(ProtonParser.Source("second.conf", "second")))
        val batch = ProtonStructuredExporter.Batch(emptyList(), listOf("old error"))
        state.publish(old, batch)
        state.fail(old, "old error")
        assertNull(state.result)
        assertNull(state.error)
        val next = state.beginConversion()
        state.change(state.options.copy(noJunk = true))
        state.publish(next, batch)
        assertNull(state.result)
    }

    @Test fun resetRejectsLateImportEvenIfSourcesWereEmpty() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val revision = requireNotNull(state.beginImport())
        val loaded = listOf(ProtonParser.Source("test.conf", "test"))
        state.reset()
        assertFalse(state.publishImport(revision, loaded))
        assertTrue(state.sources.isEmpty())
        assertTrue(state.publishImport(requireNotNull(state.beginImport()), loaded))
        assertEquals(loaded, state.sources)
    }

    @Test fun sourceEditsInvalidateImportButOptionChangesDoNot() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val revision = requireNotNull(state.beginImport())
        state.change(state.options.copy(noJunk = true))
        val first = listOf(ProtonParser.Source("first.conf", "first"))
        assertTrue(state.publishImport(revision, first))
        assertFalse(state.publishImport(revision, listOf(ProtonParser.Source("old.conf", "old"))))
        assertEquals(first, state.sources)
    }

    @Test fun editConfigurationKeepsSourcesAndOptionsAndRejectsStaleResult() {
        val state = ProtonScreenState(ProtonConfExporter.Options(noJunk = true,
            paddingHeaders = mapOf("s1" to "12", "h1" to "100-199")))
        val sources = listOf(ProtonParser.Source("test.conf", "test"))
        state.updateSources(sources)
        val options = state.options
        val sourceRevision = state.sourceRevision
        val revision = state.beginConversion()
        val batch = ProtonStructuredExporter.Batch(listOf(ProtonConfExporter.Output("test.conf", "output")), emptyList())
        state.publish(revision, batch)
        state.editConfiguration()
        assertNull(state.result)
        assertNull(state.error)
        assertTrue(state.advanced)
        assertEquals(sources, state.sources)
        assertEquals(options, state.options)
        assertEquals(sourceRevision, state.sourceRevision)
        state.publish(revision, batch)
        assertNull(state.result)
        state.publish(state.beginConversion(), batch)
        assertSame(batch, state.result)
    }

    @Test fun editRetainsLastResultAndRestoresWithoutReimport() {
        val initial = ProtonConfExporter.Options()
        val state = ProtonScreenState(initial)
        val sources = listOf(ProtonParser.Source("original.conf", "original"))
        state.updateSources(sources)
        val applied = initial.copy(port = 12345, mtu = 1380, keepalive = 25)
        val batch = ProtonStructuredExporter.Batch(
            listOf(ProtonConfExporter.Output("original.conf", "converted")), emptyList(), applied)
        state.publish(state.beginConversion(), batch)
        state.editConfiguration()
        assertEquals(applied, state.options)
        assertEquals(sources, state.sources)
        assertTrue(state.canRestoreResult)
        state.change(applied.copy(mtu = 1400))
        state.fail(state.beginConversion(), "invalid edit")
        assertTrue(state.canRestoreResult)
        state.restoreResult()
        assertSame(batch, state.result)
        assertEquals(initial, state.options)
        assertEquals(sources, state.sources)
        state.editConfiguration()
        state.reset()
        assertFalse(state.canRestoreResult)
        assertTrue(state.sources.isEmpty())
    }

    @Test fun editorActionsRespectSourcesResultAndResetConfirmation() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        assertTrue(state.isEditing)
        assertFalse(state.canConvert)
        state.requestReset()
        assertFalse(state.resetRequested)
        val sources = listOf(ProtonParser.Source("test.conf", "test"))
        state.updateSources(sources)
        assertTrue(state.canConvert)
        val options = state.options
        state.requestReset()
        assertTrue(state.resetRequested)
        assertFalse(state.canConvert)
        state.dismissReset()
        assertTrue(state.canConvert)
        assertEquals(sources, state.sources)
        val batch = ProtonStructuredExporter.Batch(listOf(ProtonConfExporter.Output("test.conf", "output")), emptyList())
        state.publish(state.beginConversion(), batch)
        assertFalse(state.isEditing)
        assertFalse(state.canConvert)
        state.editConfiguration()
        assertTrue(state.canConvert)
        state.requestReset()
        state.confirmReset()
        assertTrue(state.sources.isEmpty())
        assertEquals(options, state.options)
        assertFalse(state.resetRequested)
        assertFalse(state.canConvert)
    }

    @Test fun pendingImportBlocksConversionAndCanBeResetWithNoSources() = runBlocking {
        var conversions = 0
        val state = ProtonScreenState(ProtonConfExporter.Options()) { _, _ ->
            conversions++
            ProtonStructuredExporter.Batch(emptyList(), emptyList())
        }
        val first = requireNotNull(state.beginImport())
        assertTrue(state.importing)
        assertTrue(state.busy)
        assertTrue(state.canReset)
        assertNull(state.beginImport())
        state.requestReset()
        state.confirmReset()
        assertFalse(state.busy)
        assertFalse(state.publishImport(first, listOf(ProtonParser.Source("old.conf", "old"))))
        val next = requireNotNull(state.beginImport())
        state.finishImport(first)
        assertTrue(state.importing)
        assertTrue(state.publishImport(next, listOf(ProtonParser.Source("new.conf", "new"))))
        val pending = requireNotNull(state.beginImport())
        assertFalse(state.canConvert)
        state.convert(this)
        assertEquals(0, conversions)
        state.cancelWork()
        assertTrue(state.canConvert)
        assertFalse(state.publishImport(pending, listOf(ProtonParser.Source("stale.conf", "stale"))))
        assertEquals("new.conf", state.sources.single().name)
    }

    @Test fun cancellingOrResettingImportCancelsReadAndRejectsStaleCallback() = runBlocking {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val loaded = listOf(ProtonParser.Source("new.conf", "new"))
        for (reset in listOf(false, true)) {
            val token = requireNotNull(state.beginImport())
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val read = launch(start = CoroutineStart.UNDISPATCHED) {
                state.readImport(token) {
                    try {
                        started.complete(Unit)
                        awaitCancellation()
                    } finally { stopped.complete(Unit) }
                }
            }
            started.await()
            if (reset) {
                state.requestReset()
                state.confirmReset()
            } else state.cancelWork()
            assertFalse(state.busy)
            val next = requireNotNull(state.beginImport())
            stopped.await()
            read.join()
            assertFalse(state.publishImport(token, loaded))
            state.finishImport(token)
            assertTrue(state.isImportCurrent(next))
            assertEquals(loaded, state.readImport(next) { loaded })
            assertTrue(state.publishImport(next, loaded))
            assertEquals(loaded, state.sources)
        }
    }

    @Test fun staleImportCannotStartReading() = runBlocking {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val stale = requireNotNull(state.beginImport())
        state.cancelWork()
        val next = requireNotNull(state.beginImport())
        var reads = 0
        assertNull(state.readImport(stale) { ++reads })
        assertEquals(0, reads)
        assertTrue(state.isImportCurrent(next))
        assertEquals(1, state.readImport(next) { ++reads })
        state.finishImport(next)
    }

    @Test fun cancelledConversionCannotPublishErrorOrClearNewOperation() = runBlocking {
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val firstFinished = CompletableDeferred<Unit>()
        var calls = 0
        val batch = ProtonStructuredExporter.Batch(listOf(ProtonConfExporter.Output("new.conf", "new")), emptyList())
        val state = ProtonScreenState(ProtonConfExporter.Options()) { _, _ ->
            if (++calls == 1) {
                try { withContext(NonCancellable) { firstGate.await(); error("late error") } }
                finally { firstFinished.complete(Unit) }
            } else {
                secondGate.await()
                batch
            }
        }
        state.updateSources(listOf(ProtonParser.Source("test.conf", "test")))
        state.convert(this)
        assertTrue(state.busy)
        state.convert(this)
        assertEquals(1, calls)
        state.cancelWork()
        assertFalse(state.busy)
        state.convert(this)
        assertTrue(state.busy)
        firstGate.complete(Unit)
        firstFinished.await()
        yield()
        assertTrue(state.busy)
        assertNull(state.error)
        assertNull(state.result)
        secondGate.complete(Unit)
        while (state.busy) yield()
        assertSame(batch, state.result)
        assertNull(state.error)
        assertEquals(2, calls)
    }

    @Test fun warpChainAllowsOneSourceWithoutCatalogAndOtherModesStillRequireIt() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val source = ProtonParser.Source("test.conf", "test")
        state.updateSources(listOf(source))
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.UDP)
        assertFalse(state.canConvert)
        state.selectOverMasque(true)
        assertTrue(state.canConvert)
        state.changeNativePort("65536")
        assertFalse(state.canConvert)
        state.changeNativePort("")
        assertTrue(state.canConvert)
        state.updateSources(listOf(source, source.copy(name = "second.conf")))
        assertFalse(state.canConvert)
        state.updateSources(listOf(source))
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.STEALTH)
        assertFalse(state.overMasque)
        assertFalse(state.canConvert)
        state.selectNativeTransport(ProtonEndpointCatalog.Transport.TCP)
        assertFalse(state.canConvert)
    }

    @Test fun ordinaryConversionEmitsSafeEventsToInjectedSink() = kotlinx.coroutines.runBlocking {
        val events = mutableListOf<Pair<String, String>>()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val state = ProtonScreenState(ProtonConfExporter.Options(),
            diagnosticSink = { event, line -> events += event to line },
            convertBatch = { _, _ ->
                entered.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            })
        state.updateSources(listOf(ProtonParser.Source("test.conf", "synthetic-secret")))
        state.convert(this)
        entered.await()
        assertTrue(events.any { it.first == "BEGIN" })
        assertTrue(state.diagnosticLines.isEmpty())
        state.cancelOperation()
        assertTrue(events.any { it.first == "CANCELLED" })
        assertFalse(events.any { it.second.contains("synthetic-secret") })
    }

}
