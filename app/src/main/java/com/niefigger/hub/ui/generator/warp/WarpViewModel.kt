package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.generator.warp.*
import com.niefigger.hub.fmt.config.MasqueHandshake
import com.niefigger.hub.config.wireguard.model.WarpAccount
import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection
import com.niefigger.hub.config.wireguard.proton.ProtonAwgNetworkCache
import com.niefigger.hub.config.wireguard.proton.ProtonNativeConnectivity
import com.niefigger.hub.bg.VpnDnsCacheNetwork
import com.niefigger.hub.fmt.PersistentDnsPolicy
import com.niefigger.hub.ui.generator.common.GeneratorPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal class WarpViewModel(
    readAsset: (String) -> String,
    private val scope: CoroutineScope,
    private val registerDpi: (suspend ((Int, Int, DpiStrategySelector.Strategy) -> Unit) -> WarpAccount)? = null,
    private val registerNetwork: suspend (WarpApi.Connection) -> WarpAccount = { WarpApi.register(it) },
    private val accountStore: WarpAccountStore? = null,
    private val masqueStore: MasqueAccountStore? = null,
    private val registerMasqueNetwork: suspend (WarpApi.Connection) -> MasqueAccount = { WarpApi.registerMasque(it) },
    initialPreferences: GeneratorPreferences = GeneratorPreferences(),
    private val diagnosticSink: ((String, String) -> Unit)? = null,
    initialRememberWg: Boolean? = null,
    initialRememberMasque: Boolean? = null,
    private val saveRememberConsent: ((Boolean, Boolean) -> Boolean)? = null,
    private val networkScope: () -> PersistentDnsPolicy.NetworkScope? = { VpnDnsCacheNetwork.capture() },
    private val monotonicMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val warpProbe: (suspend (String) -> Int)? = null,
    private val masqueProbe: (suspend (String) -> Int)? = null,
    private val strategyCache: MasqueStrategyCache? = null,
    private val strategyNetwork: (() -> MasqueNetwork?)? = null
) {
    val availableTransports get() = if (registerDpi == null || state.value.protocol == Protocol.MASQUE)
        listOf(Transport.AUTO, Transport.DIRECT, Transport.LOCAL_PROXY) else Transport.entries.toList()
    enum class Transport { AUTO, DIRECT, LOCAL_PROXY, BYEDPI }
    enum class Protocol { WIREGUARD, MASQUE }
    enum class SelectionMode(val policy: ProtonAwgSelection.Mode?) {
        MANUAL(null), ADAPTIVE(ProtonAwgSelection.Mode.ADAPTIVE),
        FIRST_VERIFIED(ProtonAwgSelection.Mode.FIRST_VERIFIED),
        LOWEST_LATENCY(ProtonAwgSelection.Mode.LOWEST_LATENCY)
    }
    data class State(
        val settings: WarpGenerator.Settings = WarpGenerator.Settings(),
        val transport: Transport = Transport.AUTO,
        val accountAddress: String? = null,
        val output: WarpConfExporter.Output? = null,
        val busy: Boolean = false,
        val strategyProgress: String? = null,
        val error: String? = null,
        val resetRequested: Boolean = false,
        val rememberAccount: Boolean = false,
        val protocol: Protocol = Protocol.WIREGUARD,
        val cacheNote: String? = null,
        val options: MasqueOptions = MasqueOptions(),
        val result: MasqueResult? = null,
        val attempts: List<MasqueEvent> = emptyList(),
        val hd5: Hd5Draft? = null,
        val masqueSettings: MasqueExporter.Settings = MasqueExporter.Settings(),
        val selectionMode: SelectionMode = SelectionMode.MANUAL,
        val reuseAwg: Boolean = true,
        val selectionAttempt: Pair<Int, Int>? = null,
        val selectedAwg: ProtonAwgSelection.Candidate? = null,
        val verifiedLatencyMs: Int? = null
    ) {
        /** An existing account can be reapplied without another registration. */
        val canShowEditActions: Boolean get() = accountAddress != null && (output == null || busy)
    }
    val canProbe get() = masqueProbe != null
    private var preferredAwg = if (warpProbe != null) SelectionMode.ADAPTIVE else SelectionMode.MANUAL
    private val pool by lazy { MasquePool(readAsset("generator/masque_endpoints.json")) }
    private val selection = MasqueSelection(cache = strategyCache)
    private var preferredMasque = if (canProbe) MasqueMode.ADAPTIVE else MasqueMode.MANUAL
    val registeredEndpoint get() = masqueAccount?.let { "${it.server}:${it.port}" }

    private fun editable() = !disposed && !state.value.busy && !state.value.resetRequested &&
        state.value.protocol == Protocol.MASQUE

    fun canVerify(ms: MasqueExporter.Settings) = canProbe && ms.format == MasqueExporter.Format.NF_CORE

    fun masqueDefaults(region: MasqueRegion) = try {
        pool.defaults(region).joinToString(", ")
    } catch (_: Exception) { "" }

    fun hd5(value: Hd5Draft?) {
        if (!editable()) return
        selection.clear()
        mutableState.value = state.value.copy(hd5 = value, cacheNote = null, output = null,
            result = null, attempts = emptyList(), error = null)
    }

    fun options(value: MasqueOptions) {
        if (!editable()) return
        val s = state.value
        if (value.mode.active && !canVerify(s.masqueSettings)) return
        if (value.mode != s.options.mode) preferredMasque = value.mode
        if (value != s.options) selection.clear()
        mutableState.value = s.copy(options = value, cacheNote = null, output = null, result = null, attempts = emptyList(), error = null)
    }

    fun changeSni(mode: SniMode) {
        if (!editable()) return
        val s = state.value
        val chosen = try {
            when (mode) {
                SniMode.DEFAULT -> MasqueExporter.DEFAULT_SNI
                SniMode.RANDOM -> pool.roll(s.options, s.masqueSettings.sni, kotlin.random.Random.Default)
                SniMode.CUSTOM -> s.masqueSettings.sni
            }
        } catch (_: Exception) {
            mutableState.value = s.copy(error = awgText("Check the SNI list.", "Проверьте список SNI."))
            return
        }
        masqueSettings(s.masqueSettings.copy(sni = chosen))
        options(state.value.options.copy(sniMode = mode))
    }

    private fun cachePolicy(s: State) = listOf(s.transport.name, s.masqueSettings.format.name,
        s.masqueSettings.http.name, s.options.sniMode.name).joinToString("|") + if (s.options.onlySelectedHttp) "|fixed" else ""

    /** Metadata only. Never register an account or start a tunnel on opening the settings. */
    suspend fun lastMasqueCheck(): Long? {
        val cache = strategyCache ?: return null
        val s = state.value
        if (!editable() || !s.options.reuse || !canVerify(s.masqueSettings)) return null
        val current = masqueAccount
        return optionalCache {
            withContext(Dispatchers.IO) {
                val account = current ?: if (s.rememberAccount) masqueStore?.load() else null
                val link = strategyNetwork?.invoke()
                if (account == null || link?.durable == null) return@withContext null
                val candidates = pool.candidates(account, s.masqueSettings, s.options.copy(mode = MasqueMode.ADAPTIVE))
                cache.lookup(account, link, cachePolicy(s), candidates)?.checkedAt
            }
        }
    }

    fun setMasqueReuse(value: Boolean) = modifyCache(value)
    fun clearMasque() = modifyCache(null)

    private fun modifyCache(reuse: Boolean?) {
        if (!editable()) return
        selection.clear()
        val s = state.value
        val updated = s.copy(result = null, attempts = emptyList(), error = null,
            options = s.options.copy(reuse = reuse ?: s.options.reuse), cacheNote = null)
        val cache = strategyCache
        if (cache == null) {
            mutableState.value = updated
            return
        }
        val id = ++revision
        mutableState.value = s.copy(busy = true, cacheNote = null)
        val started = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val ok = optionalCache {
                    if (reuse == null) cache.clear() else cache.setEnabled(reuse)
                    true
                } == true
                if (id == revision) mutableState.value = if (ok)
                    updated.copy(busy = true, cacheNote = if (reuse == null)
                        awgText("MASQUE cache cleared", "Кэш MASQUE очищен") else null)
                else s.copy(busy = true, error = awgText("Cache update failed", "Не удалось изменить кэш"))
            } finally {
                if (id == revision) {
                    job = null
                    mutableState.update { it.copy(busy = false) }
                }
            }
        }
        job = started.takeUnless { it.isCompleted }
    }

    fun findMasque(extended: Boolean) {
        if (!editable() || !canVerify(state.value.masqueSettings)) return
        renderMasque(extended = extended, search = true)
    }

    private fun recordMasque(id: Long, event: MasqueEvent) {
        if (id != revision || disposed) return
        val line = "${System.currentTimeMillis()} ${event.line()}"
        if (diagnosticSink == null) mutableLogs.update { (it + line).takeLast(200) }
        else diagnosticSink.invoke("MASQUE_" + event.stage.name, line)
        if (event.candidate != null && event.stage != MasqueStage.RELEASE) {
            mutableState.update { s ->
                s.copy(attempts = (s.attempts.filterNot { it.attempt == event.attempt } + event).takeLast(16))
            }
        }
    }
    private val generator = WarpGenerator(readAsset)
    private data class AwgScope(val network: PersistentDnsPolicy.NetworkScope, val transport: Transport)
    private val awgCache = ProtonAwgNetworkCache<AwgScope>(monotonicMs)
    private fun physicalScope(): PersistentDnsPolicy.NetworkScope? =
        networkScope()?.takeIf { it.bootCount >= 0 && it.handle != 0L && it.interfaceName.isNotBlank() }

    fun selectionMode(value: SelectionMode) {
        val s = state.value
        if (disposed || s.busy || s.resetRequested || s.protocol != Protocol.WIREGUARD ||
            s.settings.format != WarpGenerator.Format.AWG || value == s.selectionMode) return
        preferredAwg = value
        // A deliberate switch to Manual exposes the last verified tuple for editing.
        val settings = if (value == SelectionMode.MANUAL && s.settings == originalWg)
            appliedWg ?: s.settings else if (value != SelectionMode.MANUAL) recoverAutomaticSettings(s.settings) else s.settings
        mutableState.value = s.copy(selectionMode = value, settings = settings, output = null, error = null,
            selectedAwg = null, verifiedLatencyMs = null)
    }

    fun reuseAwg(value: Boolean) {
        val s = state.value
        if (disposed || s.busy || s.resetRequested || s.protocol != Protocol.WIREGUARD ||
            s.selectionMode == SelectionMode.MANUAL) return
        if (!value) awgCache.clear()
        mutableState.value = s.copy(reuseAwg = value)
    }
    val presets get() = generator.presets
    val canRememberAccount: Boolean get() = if (state.value.protocol == Protocol.MASQUE) masqueStore != null else accountStore != null
    private fun registration(value: GeneratorPreferences.Registration, masque: Boolean): Transport {
        val transport = Transport.valueOf(value.name)
        return if (transport == Transport.BYEDPI && (masque || registerDpi == null)) Transport.AUTO else transport
    }
    private val mutableState = MutableStateFlow(State(options = MasqueOptions(mode = preferredMasque, reuse = strategyCache?.enabled() ?: true), selectionMode = preferredAwg, rememberAccount =
        accountStore != null && (initialRememberWg ?: accountStore.exists()),
        transport = registration(initialPreferences.wg, false)))
    val state = mutableState.asStateFlow()
    private val mutableLogs = MutableStateFlow<List<String>>(emptyList())
    val logs = mutableLogs.asStateFlow()

    private enum class LogEvent {
        BEGIN, INVALID_SETTINGS, CACHE_LOAD, CACHE_HIT, CACHE_MISS, SESSION_REUSE,
        REGISTER, DIRECT_PREFLIGHT, PREFLIGHT_UNAVAILABLE, BYEDPI_ATTEMPT,
        MASQUE_REGISTRATION, WIREGUARD_REGISTRATION, REGISTERED, CACHE_SAVE, RENDER, SUCCESS, FAILED, CANCELLED, ACCOUNT_RESET,
        AWG_ATTEMPT, AWG_REJECTED, AWG_HINT, AWG_VERIFIED
    }
    private enum class LogCode { DNS, TLS, TIMEOUT, NETWORK, PREFLIGHT, INVALID_INPUT, OTHER }
    private fun classify(error: Exception): LogCode = when (error) {
        is WarpApiHosts.PreflightUnavailable -> LogCode.PREFLIGHT
        is java.net.SocketTimeoutException -> LogCode.TIMEOUT
        is java.net.UnknownHostException -> LogCode.DNS
        is javax.net.ssl.SSLException -> LogCode.TLS
        is IllegalArgumentException -> LogCode.INVALID_INPUT
        is java.io.IOException -> LogCode.NETWORK
        else -> LogCode.OTHER
    }

    // No raw error text, strategy strings, addresses, account IDs or credentials.
    private fun log(id: Long, event: LogEvent, code: LogCode? = null, attempt: Int? = null,
                    latencyMs: Int? = null, candidate: ProtonAwgSelection.Candidate? = null,
                    registration: WarpRegistrationTrace.Event? = null,
                    rejection: WarpAdaptivePreparation.Rejection? = null) {
        if (disposed || id != revision) return
        val s = state.value
        val line = buildString {
            append(System.currentTimeMillis()).append(" ").append(event.name)
            append(" protocol=").append(s.protocol.name).append(" transport=").append(s.transport.name)
            if (s.protocol == Protocol.MASQUE) append(" http=").append(s.masqueSettings.http.name)
            registration?.let { append(" ").append(it.fields()) }
            rejection?.let {
                append(" profile=").append(it.profile).append(" stage=").append(it.stage)
                append(" code=").append(it.code)
            }
            code?.let { append(" code=").append(it.name) }
            attempt?.takeIf { it in 1..10000 }?.let { append(" attempt=").append(it) }
            latencyMs?.takeIf { it > 0 }?.let { append(" latency_ms=").append(it) }
            candidate?.takeIf(ProtonAwgSelection::isSupportedCandidate)?.let {
                append(" profile=").append(it.strategyLabel)
            }
        }
        if (diagnosticSink == null) mutableLogs.update { (it + line).takeLast(200) }
        else diagnosticSink.invoke(event.name, line)
    }
    fun clearLogs() { if (!disposed && !state.value.busy) mutableLogs.value = emptyList() }
    fun logsText(): String = "WARP Generator diagnostics v1 (epoch milliseconds; generation only)\n" + logs.value.joinToString("\n")
    private var account: WarpAccount? = null
    private var masqueAccount: MasqueAccount? = null
    private var rememberWg = mutableState.value.rememberAccount
    private var rememberMasque = masqueStore != null && (initialRememberMasque ?: masqueStore.exists())
    private var http1Only = initialPreferences.warpHttp1Only
    private var wgTransport = registration(initialPreferences.wg, false)
    private var masqueTransport = registration(initialPreferences.masque, true)
    private var seed: WarpPresets.Seed? = null
    private var appliedWg: WarpGenerator.Settings? = null
    private var originalWg: WarpGenerator.Settings? = null
    private var job: Job? = null
    @Volatile private var revision = 0L
    private var disposed = false

    // UI entry points must be called on the main thread.
    fun protocol(value: Protocol) {
        val s = mutableState.value
        if (disposed || s.busy || s.resetRequested || value == s.protocol) return
        val masque = value == Protocol.MASQUE
        if (s.protocol == Protocol.MASQUE) masqueTransport = s.transport else wgTransport = s.transport
        mutableState.value = s.copy(protocol = value, cacheNote = null, result = null, attempts = emptyList(), output = null, error = null,
            selectedAwg = null, verifiedLatencyMs = null,
            transport = if (masque) masqueTransport else wgTransport,
            accountAddress = if (masque) masqueAccount?.let { it.ipv4.ifEmpty { it.ipv6 } } else account?.ipv4,
            rememberAccount = if (masque) rememberMasque else rememberWg)
    }

    fun masqueSettings(value: MasqueExporter.Settings, selectHttp: Boolean = false) {
        val s = mutableState.value
        if (disposed || s.busy || s.resetRequested || s.protocol != Protocol.MASQUE ||
            value.format !in MasqueExporter.availableFormats ||
            value.http !in MasqueExporter.allowedHttp(value.format)) return
        val fixed = value.http != MasqueExporter.Http.AUTO &&
            (selectHttp || s.masqueSettings.http != value.http || s.options.onlySelectedHttp)
        if (s.masqueSettings != value || fixed != s.options.onlySelectedHttp) selection.clear()
        val mode = if (canVerify(value) || !preferredMasque.active) preferredMasque else MasqueMode.MANUAL
        val sniMode = if (value.sni != s.masqueSettings.sni) SniMode.CUSTOM else s.options.sniMode
        mutableState.value = s.copy(masqueSettings = value, cacheNote = null,
            options = s.options.copy(mode = mode, sniMode = sniMode, onlySelectedHttp = fixed),
            output = null, result = null, attempts = emptyList(), error = null)
    }

    fun settings(value: WarpGenerator.Settings) {
        if (disposed || mutableState.value.busy || mutableState.value.resetRequested ||
            mutableState.value.protocol != Protocol.WIREGUARD || mutableState.value.settings == value) return
        val before = mutableState.value.settings
        // A deliberate variant/domain/format change must not reuse an automatically
        // materialized signature from the old variant. Explicit custom values survive.
        val applied = appliedWg
        val original = originalWg
        var next = value
        if (applied != null && original != null && (value.format != before.format ||
                value.variant != before.variant || value.domain != before.domain || value.nativeProfile != before.nativeProfile)) {
            next = next.copy(i = next.i.mapIndexed { index, v ->
                if (v == applied.i[index] && original.i[index].isBlank()) "" else v
            })
        }
        mutableState.value = mutableState.value.copy(settings = next, error = null, output = null,
            selectionMode = if (next.format == WarpGenerator.Format.AWG) preferredAwg else SelectionMode.MANUAL,
            selectedAwg = null, verifiedLatencyMs = null)
    }

    fun transport(value: Transport) {
        if (!disposed && !mutableState.value.busy && !mutableState.value.resetRequested &&
            mutableState.value.accountAddress == null && value in availableTransports)
            mutableState.value = mutableState.value.copy(transport = value)
    }

    fun applyRegistrationDefaults(p: GeneratorPreferences, previous: GeneratorPreferences? = null) {
        val s = mutableState.value
        if (disposed || s.busy || s.resetRequested) return
        if (previous?.warpHttp1Only != p.warpHttp1Only) http1Only = p.warpHttp1Only
        if (previous?.wg != p.wg) {
            wgTransport = registration(p.wg, false)
            if (s.protocol == Protocol.WIREGUARD) mutableState.value = s.copy(transport = wgTransport)
        }
        if (previous?.masque != p.masque) {
            masqueTransport = registration(p.masque, true)
            if (s.protocol == Protocol.MASQUE) mutableState.value = s.copy(transport = masqueTransport)
        }
    }

    fun remembersAccount(protocol: Protocol): Boolean =
        if (protocol == Protocol.MASQUE) rememberMasque else rememberWg

    fun supportsAccountStorage(protocol: Protocol): Boolean =
        if (protocol == Protocol.MASQUE) masqueStore != null else accountStore != null

    /** Change either account's opt-in without switching the editor protocol or output. */
    fun rememberAccountFor(protocol: Protocol, value: Boolean): Boolean {
        val s = mutableState.value
        if (disposed || s.busy || s.resetRequested || !supportsAccountStorage(protocol)) return false
        if (remembersAccount(protocol) == value) return true
        val masque = protocol == Protocol.MASQUE
        return try {
            if (!value) {
                if (masque) masqueStore?.clear() else accountStore?.clear()
            }
            if (saveRememberConsent?.invoke(masque, value) == false) return false
            if (masque) rememberMasque = value else rememberWg = value
            if (s.protocol == protocol) mutableState.value = s.copy(rememberAccount = value, error = null)
            true
        } catch (_: Exception) {
            if (s.protocol == protocol) mutableState.value = s.copy(error = "Cannot clear saved WARP account")
            false
        }
    }

    fun rememberAccount(value: Boolean) { rememberAccountFor(mutableState.value.protocol, value) }

    fun editConfiguration() {
        if (!disposed && !mutableState.value.busy && !mutableState.value.resetRequested) {
            val s = mutableState.value
            mutableState.value = s.copy(output = null, result = null, attempts = emptyList(), error = null,
                selectedAwg = null, verifiedLatencyMs = null,
                settings = if (s.protocol == Protocol.WIREGUARD && s.output != null && s.selectionMode == SelectionMode.MANUAL)
                    appliedWg ?: s.settings else s.settings)
        }
    }

    fun generate() {
        // First generation needs a seed; editing reuses the current one.
        if (!disposed && !mutableState.value.busy && !mutableState.value.resetRequested) render(false)
    }

    fun regenerate() {
        // Randomize configuration parameters, not account credentials.
        if (!disposed && !mutableState.value.busy && !mutableState.value.resetRequested && mutableState.value.accountAddress != null) render(true)
    }

    fun cancel() {
        // All transports now cancel their active call. Keep the UI busy until
        // the registration has unwound; another POST must not overlap it.
        job?.cancel()
    }

    fun requestResetAccount() {
        if (disposed || mutableState.value.busy || (mutableState.value.accountAddress == null && !mutableState.value.rememberAccount)) return
        mutableState.value = mutableState.value.copy(resetRequested = true)
    }

    fun dismissResetAccount() {
        if (!disposed && mutableState.value.resetRequested)
            mutableState.value = mutableState.value.copy(resetRequested = false)
    }

    fun confirmResetAccount() {
        if (disposed || mutableState.value.busy || !mutableState.value.resetRequested) return
        val masque = mutableState.value.protocol == Protocol.MASQUE
        try { if (masque) masqueStore?.clear() else accountStore?.clear() } catch (_: Exception) {
            mutableState.value = mutableState.value.copy(error = "Cannot clear saved WARP account", resetRequested = false)
            return
        }
        if (masque) selection.clear()
        log(revision, LogEvent.ACCOUNT_RESET)
        if (masque) masqueAccount = null else {
            account = null; seed = null; appliedWg = null; originalWg = null; awgCache.clear()
        }
        mutableState.value = mutableState.value.copy(accountAddress = null, output = null, result = null, attempts = emptyList(),
            error = null, resetRequested = false, selectedAwg = null, verifiedLatencyMs = null)
    }

    /** End this session permanently; invalidate callbacks before cancelling work. */
    fun dispose() {
        if (disposed) return
        disposed = true
        selection.clear()
        revision++
        masqueAccount = null
        account = null
        seed = null
        appliedWg = null
        originalWg = null
        awgCache.clear()
        val active = job
        job = null
        mutableState.value = State()
        mutableLogs.value = emptyList()
        active?.cancel()
    }

    private suspend fun <T> traceRegistration(
        id: Long, transport: Transport, event: LogEvent,
        onFailure: (WarpRegistrationTrace.Event?) -> Unit, action: suspend () -> T
    ): T {
        val trace = WarpRegistrationTrace()
        trace.prepare(when (transport) {
            Transport.LOCAL_PROXY -> WarpRegistrationTrace.Route.LOCAL_PROXY
            Transport.BYEDPI -> WarpRegistrationTrace.Route.BYEDPI
            else -> WarpRegistrationTrace.Route.DIRECT
        })
        var failure: WarpRegistrationTrace.Event? = null
        try {
            val http = if (http1Only) WarpRegistrationHttp.HTTP_1_1 else WarpRegistrationHttp.NEGOTIATE
            return withContext(trace + http) { action() }
        } catch (e: Exception) {
            trace.finish(e)
            failure = trace.events.lastOrNull { it.code != null }
            onFailure(failure)
            throw e
        } finally {
            // Publish immutable categories after IO unwinds. The last failure
            // is emitted by FAILED/CANCELLED, never with raw exception text.
            for (record in trace.events) {
                if (record !== failure) log(id, event, registration = record)
            }
        }
    }

    private suspend fun register(transport: Transport, id: Long): WarpAccount {
        fun progress(message: String) {
            mutableState.update { state ->
                if (id == revision) state.copy(strategyProgress = message) else state
            }
        }

        suspend fun nativeDpi(): WarpAccount {
            currentCoroutineContext().ensureActive()
            currentCoroutineContext()[WarpRegistrationTrace]?.prepare(WarpRegistrationTrace.Route.BYEDPI)
            WarpRateLimit.shared.check()
            return requireNotNull(registerDpi) { "Native ByeDPI is not available on this platform" }
                .invoke { index, count, strategy ->
                    log(id, LogEvent.BYEDPI_ATTEMPT, attempt = index)
                    progress("ByeDPI strategy $index/$count · ${strategy.name}")
                }
        }

        return when (transport) {
            Transport.AUTO -> {
                log(id, LogEvent.DIRECT_PREFLIGHT)
                progress("Checking WARP API · Direct / TLS")
                try {
                    registerNetwork(WarpApi.Connection.Direct)
                } catch (failure: WarpApiHosts.PreflightUnavailable) {
                    // Only exhausted read-only preflight can trigger this transition.
                    // HTTP errors, TLS validation and ambiguous POST failures remain terminal.
                    currentCoroutineContext().ensureActive()
                    log(id, LogEvent.PREFLIGHT_UNAVAILABLE, LogCode.PREFLIGHT)
                    if (registerDpi == null) throw failure
                    progress("WARP API unavailable · trying ByeDPI")
                    nativeDpi()
                }
            }
            Transport.DIRECT -> registerNetwork(WarpApi.Connection.Direct)
            Transport.LOCAL_PROXY -> registerNetwork(WarpApi.Connection.LocalProxy)
            Transport.BYEDPI -> nativeDpi()
        }
    }

    private fun renderMasque(newSeed: Boolean = false, extended: Boolean = false, search: Boolean = false) {
        val id = ++revision
        log(id, LogEvent.BEGIN)
        val initial = state.value.copy(output = null, cacheNote = null, result = null, attempts = emptyList(), error = null)
        val basePolicy = if (search) initial.options.copy(mode = MasqueMode.ADAPTIVE, automatic = true) else initial.options
        val policy = if (initial.hd5 != null) basePolicy.copy(onlySelectedHttp = true) else basePolicy
        if (initial.hd5 != null && (!initial.masqueSettings.isHd5Exit() || initial.hd5.helper == null ||
                runCatching { MasqueHandshake.checkSettings(initial.hd5.settings) }.isFailure)) {
            mutableState.value = initial.copy(error = hd5Warning())
            return
        }
        val snapshot = try {
            require(!policy.mode.active || canVerify(initial.masqueSettings))
            val ms = initial.masqueSettings
            val resolved = if (policy.sniMode == SniMode.RANDOM && (newSeed || ms.sni.lowercase() !in pool.names(policy)))
                ms.copy(sni = pool.roll(policy, ms.sni, kotlin.random.Random.Default)) else ms
            pool.validate(resolved, policy)
            initial.copy(masqueSettings = resolved)
        } catch (e: Exception) {
            log(id, LogEvent.INVALID_SETTINGS, classify(e))
            mutableState.value = initial.copy(error = awgText(
                "Invalid MASQUE input. Check SNI, IP, ports and transport. The .1 addresses are H3 only.",
                "Проверьте SNI, IP, порты и транспорт MASQUE. Адреса .1 предназначены только для H3."))
            return
        }
        val existing = masqueAccount
        mutableState.value = snapshot.copy(busy = true, error = null)
        val started = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var registrationFailure: WarpRegistrationTrace.Event? = null
            try {
                val helper = snapshot.hd5?.let { draft ->
                    withContext(Dispatchers.IO) { draft.resolve() }
                }
                val saved = if (existing == null && snapshot.rememberAccount) {
                    log(id, LogEvent.CACHE_LOAD)
                    withContext(Dispatchers.IO) { masqueStore?.load() }.also {
                        log(id, if (it == null) LogEvent.CACHE_MISS else LogEvent.CACHE_HIT)
                    }
                } else null
                if (existing != null) log(id, LogEvent.SESSION_REUSE)
                if (existing == null && saved == null) log(id, LogEvent.REGISTER)
                val current = existing ?: saved ?: run {
                    require(snapshot.transport != Transport.BYEDPI) { "Native ByeDPI is not available for MASQUE yet" }
                    mutableState.value = mutableState.value.copy(strategyProgress = awgText("Registering MASQUE", "Регистрация MASQUE"))
                    val connection = if (snapshot.transport == Transport.LOCAL_PROXY)
                        WarpApi.Connection.LocalProxy else WarpApi.Connection.Direct
                    traceRegistration(id, snapshot.transport, LogEvent.MASQUE_REGISTRATION,
                        { registrationFailure = it }) { registerMasqueNetwork(connection) }
                }
                currentCoroutineContext().ensureActive()
                if (id != revision) return@launch
                if (existing == null && saved == null) log(id, LogEvent.REGISTERED)
                masqueAccount = current
                mutableState.value = mutableState.value.copy(accountAddress = current.ipv4.ifEmpty { current.ipv6 },
                    strategyProgress = null)
                if (snapshot.rememberAccount && saved == null) {
                    log(id, LogEvent.CACHE_SAVE)
                    withContext(Dispatchers.IO) { masqueStore?.save(current) }
                }
                log(id, LogEvent.RENDER)
                val candidates = withContext(Dispatchers.Default) {
                    pool.candidates(current, snapshot.masqueSettings, policy, h3Only = snapshot.hd5 != null)
                }
                val (selected, result) = selection.run(current, candidates, policy, extended,
                    network = {
                        if (strategyNetwork == null) withContext(Dispatchers.IO) { physicalScope() }
                        else withContext(Dispatchers.IO) { strategyNetwork.invoke() }
                    }, probe = masqueProbe,
                    report = { recordMasque(id, it) }, policy = cachePolicy(snapshot.copy(options = policy)))
                val output = snapshot.hd5?.let { draft ->
                    val graph = MasqueHandshake.update(org.json.JSONObject(selected.text), draft.settings, requireNotNull(helper))
                    WarpConfExporter.Output("warp-masque-handshake-detour.json", graph.toString(2), protectedGraph = true)
                } ?: selected
                currentCoroutineContext().ensureActive()
                if (id == revision) {
                    log(id, LogEvent.SUCCESS)
                    mutableState.value = mutableState.value.copy(output = output, result = if (helper == null) result else null)
                }
            } catch (e: CancellationException) {
                log(id, LogEvent.CANCELLED, registration = registrationFailure)
                throw e
            } catch (e: Exception) {
                val failure = registrationFailure
                log(id, LogEvent.FAILED, if (failure == null) classify(e) else null, registration = failure)
                val reason = if (failure != null) registrationError(failure, masque = true) else when (e) {
                    is MasqueFailure -> awgText("Verification failed", "Проверка не пройдена") + " · " + masqueStage(e.stage)
                    is IllegalArgumentException -> awgText("Endpoint incompatible with transport or pool",
                        "Адрес несовместим с транспортом или пулом")
                    else -> awgText("MASQUE generation failed", "Ошибка генерации MASQUE") + " · " + classify(e).name
                }
                if (id == revision) mutableState.update { it.copy(error = reason, output = null) }
            } finally {
                if (id == revision) {
                    job = null
                    mutableState.value = mutableState.value.copy(busy = false, strategyProgress = null)
                }
            }
        }
        job = started.takeUnless { it.isCompleted }
    }

    private fun recoverAutomaticSettings(value: WarpGenerator.Settings): WarpGenerator.Settings {
        val applied = appliedWg ?: return value
        val original = originalWg ?: return value
        val sameFormat = value.format == applied.format && value.nativeProfile == applied.nativeProfile
        val sameEndpoint = value.endpointMode == applied.endpointMode &&
            value.customEndpoint == applied.customEndpoint
        return value.copy(
            endpointMode = if (sameEndpoint) original.endpointMode else value.endpointMode,
            customEndpoint = if (sameEndpoint) original.customEndpoint else value.customEndpoint,
            domain = if (sameFormat && value.domain == applied.domain) original.domain else value.domain,
            i = if (sameFormat && value.variant == applied.variant && value.domain == applied.domain)
                value.i.mapIndexed { index, packet ->
                    if (packet == applied.i[index]) original.i[index] else packet
                } else value.i
        )
    }

    private fun render(newSeed: Boolean) {
        if (mutableState.value.protocol == Protocol.MASQUE) {
            renderMasque(newSeed)
            return
        }
        val id = ++revision
        log(id, LogEvent.BEGIN)
        val editor = mutableState.value.copy(output = null, selectedAwg = null, verifiedLatencyMs = null)
        val automatic = recoverAutomaticSettings(editor.settings)
        val snapshot = if (newSeed) editor.copy(settings = automatic) else editor
        val mode = snapshot.selectionMode.policy
        try {
            generator.validate(snapshot.settings)
            if (mode != null) {
                WarpAdaptivePreparation.validate(snapshot.settings)
                require(warpProbe != null) { awgText("Verification unavailable", "Проверка недоступна") }
            }
        } catch (e: IllegalArgumentException) {
            log(id, LogEvent.INVALID_SETTINGS, classify(e))
            mutableState.value = snapshot.copy(error = if (mode != null) awgConflict(snapshot.settings) ?: e.message else e.message, output = null)
            return
        }
        val existing = account
        val previousSeed = seed
        val physical = if (mode != null) physicalScope() else null
        val cacheKey = physical?.let { AwgScope(it, snapshot.transport) }
        val preferred = if (mode != null && snapshot.reuseAwg) awgCache.get(cacheKey) else null
        fun ensureNetwork() {
            if (physical != null && physicalScope() != physical) throw java.io.IOException("Physical network changed")
        }
        mutableState.value = snapshot.copy(busy = true, error = null, output = null)
        val started = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var registrationFailure: WarpRegistrationTrace.Event? = null
            try {
                val saved = if (existing == null && snapshot.rememberAccount) {
                    log(id, LogEvent.CACHE_LOAD)
                    withContext(Dispatchers.IO) { accountStore?.load() }.also {
                        log(id, if (it == null) LogEvent.CACHE_MISS else LogEvent.CACHE_HIT)
                    }
                } else null
                if (existing != null) log(id, LogEvent.SESSION_REUSE)
                if (existing == null && saved == null) log(id, LogEvent.REGISTER)
                val current = existing ?: saved ?: traceRegistration(id, snapshot.transport,
                    LogEvent.WIREGUARD_REGISTRATION, { registrationFailure = it }) {
                    register(snapshot.transport, id)
                }
                currentCoroutineContext().ensureActive()
                if (id != revision) return@launch
                if (existing == null && saved == null) log(id, LogEvent.REGISTERED)
                account = current
                mutableState.value = mutableState.value.copy(accountAddress = current.ipv4, strategyProgress = null)
                if (snapshot.rememberAccount && saved == null) {
                    log(id, LogEvent.CACHE_SAVE)
                    withContext(Dispatchers.IO) { accountStore?.save(current) }
                }
                val currentSeed = if (newSeed || previousSeed == null) presets.newSeed() else previousSeed
                seed = currentSeed
                log(id, LogEvent.RENDER)
                val selected = if (mode != null) {
                    ensureNetwork()
                    if (preferred != null) log(id, LogEvent.AWG_HINT, candidate = preferred)
                    WarpAdaptivePreparation.select(generator, current, currentSeed, snapshot.settings, mode, preferred,
                        onAttempt = { index, total ->
                            ensureNetwork()
                            log(id, LogEvent.AWG_ATTEMPT, attempt = index)
                            if (id == revision) mutableState.update { it.copy(selectionAttempt = index to total) }
                        },
                        onRejected = { rejection ->
                            log(id, LogEvent.AWG_REJECTED, attempt = state.value.selectionAttempt?.first,
                                rejection = rejection)
                        },
                        probe = { config ->
                            ensureNetwork()
                            requireNotNull(warpProbe)(config).also { ensureNetwork() }
                        })
                } else null
                val output = selected?.prepared ?: withContext(Dispatchers.Default) {
                    generator.renderForEdit(current, currentSeed, snapshot.settings)
                }
                currentCoroutineContext().ensureActive()
                ensureNetwork()
                if (id == revision) {
                    originalWg = if (selected != null) snapshot.settings else automatic
                    appliedWg = output.editorSettings
                    if (selected != null) {
                        if (snapshot.reuseAwg) awgCache.remember(cacheKey, selected.candidate)
                        log(id, LogEvent.AWG_VERIFIED, attempt = selected.attempts,
                            latencyMs = selected.latencyMs, candidate = selected.candidate)
                    }
                    log(id, LogEvent.SUCCESS)
                    mutableState.value = mutableState.value.copy(output = output.output,
                        selectedAwg = selected?.candidate, verifiedLatencyMs = selected?.latencyMs)
                }
            } catch (e: CancellationException) {
                log(id, LogEvent.CANCELLED, registration = registrationFailure)
                throw e
            } catch (e: Exception) {
                val failure = registrationFailure
                log(id, LogEvent.FAILED, if (failure == null) classify(e) else null, registration = failure)
                if (id == revision) {
                    if (e is ProtonAwgSelection.StandaloneExhausted && physicalScope() == physical) awgCache.forget(cacheKey)
                    mutableState.value = mutableState.value.copy(
                        error = when {
                            failure != null -> registrationError(failure, masque = false)
                            mode != null -> "WARP verification failed — see diagnostics"
                            else -> e.message ?: "WARP generation failed"
                        },
                        output = null, selectedAwg = null, verifiedLatencyMs = null)
                }
            } finally {
                if (id == revision) {
                    job = null
                    mutableState.value = mutableState.value.copy(busy = false, strategyProgress = null, selectionAttempt = null)
                }
            }
        }
        // An undispatched coroutine can fail synchronously before assignment.
        // Do not retain its completed job (or captured state) while idle.
        job = started.takeUnless { it.isCompleted }
    }
}
