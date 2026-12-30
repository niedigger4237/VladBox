package com.niefigger.hub.ui.generator.proton

import com.niefigger.hub.config.wireguard.proton.HandshakeIssue
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import com.niefigger.hub.fmt.config.ProtonWarpProfile
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import org.json.JSONObject
import com.niefigger.hub.generator.proton.ProtonMasquePreparation
import com.niefigger.hub.generator.proton.ProtonAwgPreparation
import com.niefigger.hub.config.wireguard.proton.ProtonMasqueChain
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics
import com.niefigger.hub.config.wireguard.proton.ProtonWarpProbe
import com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection
import com.niefigger.hub.config.wireguard.proton.ProtonAwgNetworkCache
import com.niefigger.hub.fmt.PersistentDnsPolicy
import com.niefigger.hub.generator.warp.WarpApi
import com.niefigger.hub.generator.warp.MasqueExporter
import com.niefigger.hub.config.wireguard.proton.ProtonHandshake
import com.niefigger.hub.config.wireguard.proton.ProtonImport
import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.proton.ProtonNativeExporter
import com.niefigger.hub.config.wireguard.proton.ProtonEndpointCatalog
import com.niefigger.hub.generator.proton.ProtonPresets
import com.niefigger.hub.config.wireguard.ProtonConfExporter
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.niefigger.hub.ui.generator.common.GeneratorPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Session-only screen data. Never put credentials or exports in saveable state. */
internal class ProtonScreenState(
    initial: ProtonConfExporter.Options,
    private val masqueSession: ProtonMasquePreparation.Session = ProtonMasquePreparation.Session(),
    private val awgSession: ProtonAwgPreparation.Session? = null,
    private val chainProbe: (suspend (String) -> Int)? = null,
    initialPreferences: GeneratorPreferences = GeneratorPreferences(),
    private val diagnosticSink: ((String, String) -> Unit)? = null,
    private val networkScope: () -> PersistentDnsPolicy.NetworkScope? = { null },
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val convertBatch: suspend (List<ProtonParser.Source>, ProtonConfExporter.Options) -> ProtonStructuredExporter.Batch =
        { input, options ->
            withContext(Dispatchers.Default) {
                val context = currentCoroutineContext()
                ProtonStructuredExporter.convert(input, options) { context.ensureActive() }
            }
        }
) {
    var diagnosticLines by mutableStateOf<List<String>>(emptyList())
        private set
    private fun recordDiagnostic(entry: ProtonDiagnostics.Entry) {
        val line = "${System.currentTimeMillis()} ${entry.line()}"
        if (diagnosticSink == null) diagnosticLines = (diagnosticLines + line).takeLast(200)
        else diagnosticSink.invoke(entry.event.name, line)
    }
    fun reportImportFailure(code: Code) {
        recordDiagnostic(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.FAILURE, code))
    }
    fun clearDiagnostics() { if (!busy) diagnosticLines = emptyList() }
    fun diagnosticsText(): String = "NieFigger Hub Proton diagnostics v1 (epoch milliseconds)\n" + diagnosticLines.joinToString("\n")
    var catalog by mutableStateOf<List<ProtonEndpointCatalog.Record>>(emptyList())
        private set
    var nativeTransport by mutableStateOf<ProtonEndpointCatalog.Transport?>(null)
        private set
    var nativePort by mutableStateOf("")
        private set
    var nativeHost by mutableStateOf("")
        private set
    val manualTcpMode: Boolean get() = nativeTransport == ProtonEndpointCatalog.Transport.TCP && catalog.isEmpty()
    val manualTcpEndpointValid: Boolean get() = ProtonNativeExporter.validManualTcpEndpoint(nativeHost, nativePort.toIntOrNull())
    private var catalogImportToken: Long? = null
    enum class Path { DIRECT, CHAIN, HANDSHAKE }
    var path by mutableStateOf(Path.DIRECT)
        private set
    val overMasque get() = path != Path.DIRECT
    val handshake get() = path == Path.HANDSHAKE
    private var handshakeHttp by mutableStateOf(MasqueExporter.Http.H2)
    val selectedHttp get() = if (handshake) handshakeHttp else masqueHttp
    val canUseAwg: Boolean get() = awgSession != null
    val canVerifyChain: Boolean get() = chainProbe != null
    private data class AwgScope(val network: PersistentDnsPolicy.NetworkScope, val localProxy: Boolean)
    private val awgCache = ProtonAwgNetworkCache<AwgScope>(monotonicMs)
    private fun physicalScope(): PersistentDnsPolicy.NetworkScope? =
        networkScope()?.takeIf { it.bootCount >= 0 && it.handle != 0L && it.interfaceName.isNotBlank() }
    var awgSelectionMode by mutableStateOf(initialPreferences.mode)
        private set
    var reuseAwg by mutableStateOf(initialPreferences.reuse)
        private set
    fun selectRankAwg(value: Boolean) {
        if (busy || resetRequested || !autoSelectAwg || !warpAwg || !verifyChain) return
        awgSelectionMode = if (value) ProtonAwgSelection.Mode.LOWEST_LATENCY else ProtonAwgSelection.Mode.FIRST_VERIFIED
        invalidate()
    }
    fun selectReuseAwg(value: Boolean) {
        if (busy || resetRequested || !autoSelectAwg || !warpAwg || !verifyChain) return
        reuseAwg = value
        if (!value) awgCache.clear()
        invalidate()
    }
    var autoSelectAwg by mutableStateOf(initialPreferences.auto)
        private set
    var awgAttempt by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var selectedAwg by mutableStateOf<ProtonAwgSelection.Candidate?>(null)
        private set
    fun selectAutoAwg(value: Boolean) {
        if (busy || resetRequested || !overMasque || !warpAwg || !verifyChain) return
        autoSelectAwg = value
        invalidate()
    }
    var verifyChain by mutableStateOf(chainProbe != null && initialPreferences.verify)
        private set
    var probeResult by mutableStateOf<ProtonMasqueChain.ProbeResult?>(null)
        private set
    fun selectVerifyChain(value: Boolean) {
        if (busy || resetRequested || !overMasque || (value && !canVerifyChain)) return
        verifyChain = value
        invalidate()
    }
    var warpAwg by mutableStateOf(false)
        private set
    fun selectWarpAwg(value: Boolean) {
        if (busy || resetRequested || !overMasque || (value && !canUseAwg)) return
        warpAwg = value
        invalidate()
    }
    var masqueLocalProxy by mutableStateOf(initialPreferences.proxy)
        private set
    var masqueHttp by mutableStateOf(MasqueExporter.Http.H2)
        private set

    fun applyPreferences(p: GeneratorPreferences, previous: GeneratorPreferences? = null) {
        if (busy || resetRequested) return
        if (previous?.verify != p.verify) verifyChain = canVerifyChain && p.verify
        if (previous?.auto != p.auto) autoSelectAwg = p.auto
        if (previous?.mode != p.mode) awgSelectionMode = p.mode
        if (previous?.reuse != p.reuse) {
            reuseAwg = p.reuse
            if (!reuseAwg) awgCache.clear()
        }
        if (previous?.proxy != p.proxy) masqueLocalProxy = p.proxy
    }

    fun selectOverMasque(value: Boolean) = selectPath(if (value) Path.CHAIN else Path.DIRECT)

    fun selectPath(value: Path) {
        if (busy || resetRequested || nativeTransport != ProtonEndpointCatalog.Transport.UDP || path == value) return
        path = value
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun changeMasqueProxy(value: Boolean) {
        if (busy || resetRequested || !overMasque) return
        masqueLocalProxy = value
        invalidate()
    }

    fun changeMasqueHttp(value: MasqueExporter.Http) {
        if (busy || resetRequested || !overMasque) return
        if (handshake) {
            if (value == MasqueExporter.Http.AUTO) return
            handshakeHttp = value
        } else masqueHttp = value
        invalidate()
    }

    fun selectNativeTransport(value: ProtonEndpointCatalog.Transport?) {
        if (busy || resetRequested || nativeTransport == value) return
        nativeTransport = value
        if (value != ProtonEndpointCatalog.Transport.UDP) path = Path.DIRECT
        nativePort = ""
        nativeHost = ""
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun changeNativeHost(value: String) {
        if (busy || resetRequested || !manualTcpMode || value.length > 64) return
        nativeHost = value
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun changeNativePort(value: String) {
        if (busy || resetRequested || value.length > 5 || value.any { it !in '0'..'9' }) return
        nativePort = value
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun clearCatalog() {
        if (busy || resetRequested) return
        catalog = emptyList()
        nativeHost = ""
        if (nativeTransport == ProtonEndpointCatalog.Transport.TCP) nativePort = ""
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun isCatalogImport(token: Long) = isImportCurrent(token) && catalogImportToken == token

    fun publishCatalog(token: Long, records: List<ProtonEndpointCatalog.Record>): Boolean {
        if (!isCatalogImport(token)) return false
        finishImport(token)
        catalog = records.toList()
        nativeHost = ""
        if (nativeTransport == ProtonEndpointCatalog.Transport.TCP) nativePort = ""
        previousResult = null; previousOptions = null
        invalidate()
        return true
    }

    var options by mutableStateOf(initial)
        private set
    var sources by mutableStateOf<List<ProtonParser.Source>>(emptyList())
        private set
    var advanced by mutableStateOf(false)
    var result by mutableStateOf<ProtonStructuredExporter.Batch?>(null)
        private set
    private var previousResult by mutableStateOf<ProtonStructuredExporter.Batch?>(null)
    private var previousOptions: ProtonConfExporter.Options? = null
    val canRestoreResult: Boolean get() = previousResult != null && !busy && !resetRequested && isEditing
    var dnsChoices by mutableStateOf<List<String>>(emptyList())
        private set
    var handshakeError by mutableStateOf<Code?>(null)
        private set
    var reopened by mutableStateOf(false)
        private set
    fun dismissDns() { dnsChoices = emptyList() }

    fun selectDns(scope: CoroutineScope, address: String) {
        if (!handshake || address !in dnsChoices || !canConvert) return
        convert(scope, address)
    }

    var error by mutableStateOf<String?>(null)
        private set
    private var operationBusy by mutableStateOf(false)
    private var importToken by mutableStateOf<Long?>(null)
    private var importRead: Job? = null
    val importing: Boolean get() = importToken != null
    val busy: Boolean get() = operationBusy || importing
    val canReset: Boolean get() = !operationBusy && !resetRequested &&
        (importing || sources.isNotEmpty() || result != null || error != null || catalog.isNotEmpty() || nativeTransport != null)
    var resetRequested by mutableStateOf(false)
        private set
    val isEditing: Boolean get() = result?.outputs.isNullOrEmpty()
    val canConvert: Boolean get() = isEditing && !busy && !resetRequested && sources.isNotEmpty() &&
        (!overMasque || sources.size == 1) &&
        (nativeTransport == null || if (manualTcpMode) sources.size == 1 && manualTcpEndpointValid
            else (overMasque || catalog.isNotEmpty()) && sources.size <= ProtonImport.MAX_FILES &&
                (nativePort.isBlank() || nativePort.toIntOrNull()?.let { it in 1..65535 } == true))
    private var operation: Job? = null
    private var operationId = 0L

    var revision = 0L
        private set
    var sourceRevision = 0L
        private set

    private fun invalidate() {
        revision++
        result = null
        probeResult = null
        selectedAwg = null
        awgAttempt = null
        error = null
        handshakeError = null
        reopened = false
        dismissDns()
    }

    fun change(next: ProtonConfExporter.Options) {
        if (operationBusy || resetRequested || options == next) return
        options = next
        invalidate()
    }

    fun updateSources(next: List<ProtonParser.Source>) {
        if (sources == next) return
        cancelImport()
        if (manualTcpMode) { nativeHost = ""; nativePort = "" }
        sources = next.toList()
        previousResult = null
        previousOptions = null
        sourceRevision++
        invalidate()
    }

    /** Allocate a unique token before opening a native picker, not after reading. */
    fun beginImport(catalogMode: Boolean = false): Long? {
        if (busy || resetRequested || !isEditing) return null
        val token = ++sourceRevision
        importToken = token
        catalogImportToken = token.takeIf { catalogMode }
        return token
    }

    fun isImportCurrent(token: Long): Boolean = importToken == token && sourceRevision == token

    /** Own only the cancellable read, not the native file picker. Called on the UI dispatcher. */
    suspend fun <T> readImport(token: Long, read: suspend () -> T): T? = coroutineScope {
        if (!isImportCurrent(token) || importRead != null) return@coroutineScope null
        val job = requireNotNull(currentCoroutineContext()[Job])
        importRead = job
        try {
            currentCoroutineContext().ensureActive()
            val value = read()
            currentCoroutineContext().ensureActive()
            value
        } finally {
            if (importRead === job) importRead = null
        }
    }

    fun finishImport(token: Long) {
        if (importToken == token) {
            importToken = null
            catalogImportToken = null
        }
    }

    /** Ignore stale native picker/read callbacks, including after cancellation. */
    fun publishImport(token: Long, next: List<ProtonParser.Source>): Boolean {
        if (!isImportCurrent(token) || isCatalogImport(token)) return false
        finishImport(token)
        if (next.isNotEmpty()) updateSources(next)
        return true
    }

    fun cancelImport() {
        if (importing) {
            importToken = null
            catalogImportToken = null
            sourceRevision++
            val activeRead = importRead
            importRead = null
            activeRead?.cancel()
        }
    }

    /** Return to the editor without discarding imported files or options. */
    fun editConfiguration() {
        if (busy || resetRequested) return
        val completed = result?.takeIf { it.outputs.isNotEmpty() } ?: return
        previousResult = completed.takeIf { nativeTransport == null }
        previousOptions = options.takeIf { nativeTransport == null }
        options = completed.editorOptions ?: options
        advanced = true
        invalidate()
    }

    /** Discard editor changes, not the original imported files. */
    fun restoreResult() {
        if (!canRestoreResult) return
        val completed = previousResult ?: return
        options = previousOptions ?: options
        invalidate()
        result = completed
        previousResult = null
        previousOptions = null
    }

    fun requestReset() {
        if (canReset) resetRequested = true
    }

    fun dismissReset() { resetRequested = false }

    fun confirmReset() {
        if (!operationBusy && resetRequested) reset()
    }

    fun reset() {
        cancelOperation()
        cancelImport()
        resetRequested = false
        sourceRevision++
        sources = emptyList()
        catalog = emptyList()
        nativeTransport = null
        nativePort = ""
        nativeHost = ""
        path = Path.DIRECT
        handshakeHttp = MasqueExporter.Http.H2
        warpAwg = false
        awgCache.clear()
        masqueHttp = MasqueExporter.Http.H2
        previousResult = null
        previousOptions = null
        invalidate()
    }

    /** Owned by the activity session; explicit cancel or session destruction ends work. */
    private var conversionDiagnosticActive = false
    fun cancelOperation() {
        if (operationBusy && conversionDiagnosticActive) recordDiagnostic(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.CANCELLED))
        conversionDiagnosticActive = false
        operationId++
        val active = operation
        operation = null
        if (operationBusy) revision++
        operationBusy = false
        awgAttempt = null
        active?.cancel()
    }

    fun cancelWork() {
        cancelOperation()
        cancelImport()
    }

    private fun launchOperation(scope: CoroutineScope, block: suspend (Long) -> Unit) {
        if (busy || resetRequested) return
        val id = ++operationId
        operationBusy = true
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { block(id) }
            finally {
                if (id == operationId) {
                    operationBusy = false
                    conversionDiagnosticActive = false
                    awgAttempt = null
                    operation = null
                }
            }
        }
        operation = job.takeUnless { it.isCompleted }
    }

    fun convert(scope: CoroutineScope) = convert(scope, null)

    private fun convert(scope: CoroutineScope, dns: String?) {
        if (!canConvert) return
        val snapshot = options
        val input = sources
        val transport = nativeTransport
        val records = catalog
        val port = nativePort.toIntOrNull()
        val manualHost = nativeHost.takeIf { manualTcpMode }
        val chain = overMasque
        val hd = handshake
        val awg = !hd && warpAwg
        val verify = !hd && chain && verifyChain
        val autoAwg = awg && verify && autoSelectAwg
        val mode = awgSelectionMode
        val remember = reuseAwg
        val connection = if (masqueLocalProxy) WarpApi.Connection.LocalProxy else WarpApi.Connection.Direct
        val physical = if (autoAwg) physicalScope() else null
        val cacheKey = physical?.let { AwgScope(it, masqueLocalProxy) }
        val preferred = if (remember) awgCache.get(cacheKey) else null
        fun ensureNetwork() {
            if (physical != null && physicalScope() != physical) {
                throw ProtonDiagnostics.NativeFailure(ProtonDiagnostics.Code.NETWORK)
            }
        }
        val masqueSettings = MasqueExporter.Settings(http = selectedHttp)
        val expected = beginConversion()
        launchOperation(scope) { id ->
            conversionDiagnosticActive = true
            val report: (ProtonDiagnostics.Entry) -> Unit = { entry ->
                if (id == operationId && revision == expected) recordDiagnostic(entry)
            }
            report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.BEGIN))
            try {
                var measured: ProtonMasqueChain.ProbeResult? = null
                var selected: ProtonAwgSelection.Candidate? = null
                val converted = if (chain) {
                    // Resolve the Proton peer before making a registration request.
                    // Reopen a complete portable export offline, without changing its transport.
                    if (hd && input.single().text.trimStart().startsWith("{")) {
                        val output = withContext(Dispatchers.Default) {
                            HandshakeIssue.checked(Code.HD_STRUCTURE) {
                                val text = input.single().text
                                AutoSelectValidator.checkJson(text, envelope = true)
                                val bean = ProtonWarpProfile.parse(JSONObject(text))
                                require(ProtonWarpProfile.isHandshake(bean))
                                ProtonConfExporter.Output("proton-handshake-detour.json", ProtonWarpProfile.export(bean))
                            }
                        }
                        if (id == operationId && revision == expected) {
                            reopened = true
                            publish(expected, ProtonStructuredExporter.Batch(listOf(output), emptyList()))
                            report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.SUCCESS))
                        }
                        return@launchOperation
                    }
                    val original = withContext(Dispatchers.Default) {
                        val source = if (hd) HandshakeIssue.checked(Code.HD_STRUCTURE) {
                            ProtonParser.parse(input.single(), handshake = true)
                        } else ProtonParser.parse(input.single())
                        if (hd && source.awg.isNotEmpty()) throw HandshakeIssue(Code.HD_TRANSPORT)
                        if (hd) HandshakeIssue.checked(Code.HD_PEER) {
                            ProtonNativeExporter.exportForWarpChain(source, records, selectedPort = port)
                        } else ProtonNativeExporter.exportForWarpChain(source, records, selectedPort = port)
                    }
                    if (hd && original.sourceDns.size > 1 && dns == null) {
                        val choices = ProtonHandshake.dnsChoices(original)
                        if (id == operationId && revision == expected) dnsChoices = choices
                        return@launchOperation
                    }
                    val proton = if (hd) ProtonHandshake.checkSource(original, dns) else original
                    report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.SOURCE_READY))
                    val prepared = if (autoAwg) {
                        ensureNetwork()
                        if (preferred != null) report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.AWG_CACHE_RECHECK))
                        val choice = ProtonAwgSelection.select(
                            choices = withContext(Dispatchers.Default) { requireNotNull(awgSession).selectionCandidates(preferred) },
                            mode = mode,
                            preferred = preferred,
                            onAttempt = { index, total ->
                                if (id == operationId && revision == expected) awgAttempt = index to total
                            },
                            prepare = { candidate ->
                                ensureNetwork()
                                report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.CANDIDATE, pooledCandidate = candidate))
                                requireNotNull(awgSession).prepare(proton, connection, candidate, report)
                            },
                            verify = { item ->
                                ensureNetwork()
                                val measured = ProtonWarpProbe.verify(item, report) { config ->
                                    ensureNetwork()
                                    requireNotNull(chainProbe)(config).also { ensureNetwork() }
                                }
                                ensureNetwork()
                                measured
                            }
                        )
                        measured = choice.latency
                        selected = choice.candidate
                        report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.SELECTED, pooledCandidate = choice.candidate))
                        choice.prepared
                    } else {
                        val item = if (awg) requireNotNull(awgSession).prepare(proton, connection, report = report)
                            else masqueSession.prepare(proton, masqueSettings, connection, report)
                        report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.PREPARED))
                        if (verify) measured = ProtonWarpProbe.verify(item, report, requireNotNull(chainProbe))
                        if (awg && measured != null) selected = ProtonAwgSelection.DEFAULT
                        if (hd) HandshakeIssue.checked(Code.HD_STRUCTURE) { ProtonHandshake.prepare(item) } else item
                    }
                    val base = if (hd) "proton-handshake-detour" else if (awg) "proton-over-amneziawg" else "proton-over-masque"
                    val suffix = if (measured != null) "-verified.json" else "-unverified.json"
                    ProtonStructuredExporter.Batch(listOf(ProtonConfExporter.Output(base + suffix,
                        prepared.chainJson)), emptyList())
                } else if (transport == null) convertBatch(input, snapshot) else
                    withContext(Dispatchers.Default) {
                        val context = currentCoroutineContext()
                        ProtonNativeExporter.convert(input, records, transport, port, manualHost = manualHost) { context.ensureActive() }
                    }
                currentCoroutineContext().ensureActive()
                ensureNetwork()
                if (id == operationId && revision == expected) {
                    publish(expected, converted)
                    probeResult = measured
                    selectedAwg = selected
                    if (autoAwg && remember && selected != null) awgCache.remember(cacheKey, selected)
                    report(ProtonDiagnostics.Entry(when {
                        converted.outputs.isEmpty() -> ProtonDiagnostics.Event.FAILURE
                        converted.errors.isNotEmpty() -> ProtonDiagnostics.Event.PARTIAL_SUCCESS
                        else -> ProtonDiagnostics.Event.SUCCESS
                    }))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (id == operationId && revision == expected) {
                    if (autoAwg && e is ProtonAwgSelection.Exhausted && physicalScope() == physical) awgCache.forget(cacheKey)
                    report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.FAILURE, ProtonDiagnostics.classify(e)))
                    if (hd && e is HandshakeIssue) handshakeError = e.code
                    else fail(expected, if (chain) "Conversion failed — see diagnostics (${ProtonDiagnostics.classify(e).name})" else e.message ?: "Conversion failed")
                }
            }
        }
    }

    fun generateDomain(scope: CoroutineScope, presets: ProtonPresets, domain: String) {
        if (busy || resetRequested || !isEditing) return
        val expected = revision
        val snapshot = options
        launchOperation(scope) { id ->
            try {
                val next = withContext(Dispatchers.Default) { presets.domainI1(snapshot, domain) }
                currentCoroutineContext().ensureActive()
                if (id == operationId && revision == expected) {
                    options = next
                    invalidate()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (id == operationId) fail(expected, e.message ?: "I1 generation failed")
            }
        }
    }

    fun beginConversion(): Long {
        invalidate()
        return revision
    }

    fun publish(expectedRevision: Long, batch: ProtonStructuredExporter.Batch) {
        if (revision == expectedRevision) {
            result = batch
            if (batch.outputs.isNotEmpty()) {
                previousResult = null
                previousOptions = null
            }
        }
    }

    fun fail(expectedRevision: Long, message: String) {
        if (revision == expectedRevision) error = message
    }
}
