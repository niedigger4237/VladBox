package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.generator.warp.*
import com.niefigger.hub.config.wireguard.model.WarpAccount
import com.niefigger.hub.config.wireguard.WarpConfExporter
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
    private val saveRememberConsent: ((Boolean, Boolean) -> Boolean)? = null
) {
    val availableTransports get() = if (registerDpi == null || state.value.protocol == Protocol.MASQUE)
        listOf(Transport.AUTO, Transport.DIRECT, Transport.LOCAL_PROXY) else Transport.entries.toList()
    enum class Transport { AUTO, DIRECT, LOCAL_PROXY, BYEDPI }
    enum class Protocol { WIREGUARD, MASQUE }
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
        val masqueSettings: MasqueExporter.Settings = MasqueExporter.Settings()
    ) {
        /** An existing account can be reapplied without another registration. */
        val canShowEditActions: Boolean get() = accountAddress != null && (output == null || busy)
    }
    private val generator = WarpGenerator(readAsset)
    val presets get() = generator.presets
    val canRememberAccount: Boolean get() = if (state.value.protocol == Protocol.MASQUE) masqueStore != null else accountStore != null
    private fun registration(value: GeneratorPreferences.Registration, masque: Boolean): Transport {
        val transport = Transport.valueOf(value.name)
        return if (transport == Transport.BYEDPI && (masque || registerDpi == null)) Transport.AUTO else transport
    }
    private val mutableState = MutableStateFlow(State(rememberAccount =
        accountStore != null && (initialRememberWg ?: accountStore.exists()),
        transport = registration(initialPreferences.wg, false)))
    val state = mutableState.asStateFlow()
    private val mutableLogs = MutableStateFlow<List<String>>(emptyList())
    val logs = mutableLogs.asStateFlow()

    private enum class LogEvent {
        BEGIN, INVALID_SETTINGS, CACHE_LOAD, CACHE_HIT, CACHE_MISS, SESSION_REUSE,
        REGISTER, DIRECT_PREFLIGHT, PREFLIGHT_UNAVAILABLE, BYEDPI_ATTEMPT,
        REGISTERED, CACHE_SAVE, RENDER, SUCCESS, FAILED, CANCELLED, ACCOUNT_RESET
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
    private fun log(id: Long, event: LogEvent, code: LogCode? = null, attempt: Int? = null) {
        if (disposed || id != revision) return
        val s = state.value
        val line = buildString {
            append(System.currentTimeMillis()).append(" ").append(event.name)
            append(" protocol=").append(s.protocol.name).append(" transport=").append(s.transport.name)
            if (s.protocol == Protocol.MASQUE) append(" http=").append(s.masqueSettings.http.name)
            code?.let { append(" code=").append(it.name) }
            attempt?.takeIf { it in 1..10000 }?.let { append(" attempt=").append(it) }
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
        mutableState.value = s.copy(protocol = value, output = null, error = null,
            transport = if (masque) masqueTransport else wgTransport,
            accountAddress = if (masque) masqueAccount?.let { it.ipv4.ifEmpty { it.ipv6 } } else account?.ipv4,
            rememberAccount = if (masque) rememberMasque else rememberWg)
    }

    fun masqueSettings(value: MasqueExporter.Settings) {
        val s = mutableState.value
        if (disposed || s.busy || s.resetRequested || s.protocol != Protocol.MASQUE ||
            value.format !in MasqueExporter.availableFormats ||
            value.http !in MasqueExporter.allowedHttp(value.format)) return
        mutableState.value = s.copy(masqueSettings = value, output = null, error = null)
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
        mutableState.value = mutableState.value.copy(settings = next, error = null, output = null)
    }

    fun transport(value: Transport) {
        if (!disposed && !mutableState.value.busy && !mutableState.value.resetRequested &&
            mutableState.value.accountAddress == null && value in availableTransports)
            mutableState.value = mutableState.value.copy(transport = value)
    }

    fun applyRegistrationDefaults(p: GeneratorPreferences) {
        val s = mutableState.value
        if (disposed || s.busy || s.resetRequested) return
        wgTransport = registration(p.wg, false)
        masqueTransport = registration(p.masque, true)
        mutableState.value = s.copy(transport = if (s.protocol == Protocol.MASQUE) masqueTransport else wgTransport)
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
            mutableState.value = s.copy(output = null, error = null,
                settings = if (s.protocol == Protocol.WIREGUARD && s.output != null)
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
        log(revision, LogEvent.ACCOUNT_RESET)
        if (masque) masqueAccount = null else { account = null; seed = null; appliedWg = null; originalWg = null }
        mutableState.value = mutableState.value.copy(accountAddress = null, output = null,
            error = null, resetRequested = false)
    }

    /** End this session permanently; invalidate callbacks before cancelling work. */
    fun dispose() {
        if (disposed) return
        disposed = true
        revision++
        masqueAccount = null
        account = null
        seed = null
        appliedWg = null
        originalWg = null
        val active = job
        job = null
        mutableState.value = State()
        mutableLogs.value = emptyList()
        active?.cancel()
    }

    private suspend fun register(transport: Transport, id: Long): WarpAccount {
        fun progress(message: String) {
            mutableState.update { state ->
                if (id == revision) state.copy(strategyProgress = message) else state
            }
        }

        suspend fun nativeDpi(): WarpAccount {
            currentCoroutineContext().ensureActive()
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

    private fun renderMasque() {
        val id = ++revision
        log(id, LogEvent.BEGIN)
        val snapshot = mutableState.value.copy(output = null)
        try {
            MasqueExporter.validate(snapshot.masqueSettings)
        } catch (e: IllegalArgumentException) {
            log(id, LogEvent.INVALID_SETTINGS, classify(e))
            mutableState.value = snapshot.copy(error = e.message ?: "Invalid MASQUE configuration")
            return
        }
        val existing = masqueAccount
        mutableState.value = snapshot.copy(busy = true, error = null)
        val started = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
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
                    mutableState.value = mutableState.value.copy(strategyProgress = "Registering MASQUE")
                    registerMasqueNetwork(if (snapshot.transport == Transport.LOCAL_PROXY)
                        WarpApi.Connection.LocalProxy else WarpApi.Connection.Direct)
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
                val output = withContext(Dispatchers.Default) { MasqueExporter.render(current, snapshot.masqueSettings) }
                currentCoroutineContext().ensureActive()
                if (id == revision) {
                    log(id, LogEvent.SUCCESS)
                    mutableState.value = mutableState.value.copy(output = output)
                }
            } catch (e: CancellationException) {
                log(id, LogEvent.CANCELLED)
                throw e
            } catch (e: Exception) {
                log(id, LogEvent.FAILED, classify(e))
                if (id == revision) mutableState.value = mutableState.value.copy(error = e.message ?: "MASQUE generation failed")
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
            renderMasque()
            return
        }
        val id = ++revision
        log(id, LogEvent.BEGIN)
        val editor = mutableState.value.copy(output = null)
        val automatic = recoverAutomaticSettings(editor.settings)
        val snapshot = if (newSeed) editor.copy(settings = automatic) else editor
        try {
            generator.validate(snapshot.settings)
        } catch (e: IllegalArgumentException) {
            log(id, LogEvent.INVALID_SETTINGS, classify(e))
            mutableState.value = snapshot.copy(error = e.message, output = null)
            return
        }
        val existing = account
        val previousSeed = seed
        mutableState.value = snapshot.copy(busy = true, error = null, output = null)
        val started = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val saved = if (existing == null && snapshot.rememberAccount) {
                    log(id, LogEvent.CACHE_LOAD)
                    withContext(Dispatchers.IO) { accountStore?.load() }.also {
                        log(id, if (it == null) LogEvent.CACHE_MISS else LogEvent.CACHE_HIT)
                    }
                } else null
                if (existing != null) log(id, LogEvent.SESSION_REUSE)
                if (existing == null && saved == null) log(id, LogEvent.REGISTER)
                val current = existing ?: saved ?: register(snapshot.transport, id)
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
                val output = withContext(Dispatchers.Default) {
                    generator.renderForEdit(current, currentSeed, snapshot.settings)
                }
                currentCoroutineContext().ensureActive()
                if (id == revision) {
                    originalWg = automatic
                    appliedWg = output.editorSettings
                    log(id, LogEvent.SUCCESS)
                    mutableState.value = mutableState.value.copy(output = output.output)
                }
            } catch (e: CancellationException) {
                log(id, LogEvent.CANCELLED)
                throw e
            } catch (e: Exception) {
                log(id, LogEvent.FAILED, classify(e))
                if (id == revision) mutableState.value = mutableState.value.copy(
                    error = e.message ?: "WARP generation failed", output = null)
            } finally {
                if (id == revision) {
                    job = null
                    mutableState.value = mutableState.value.copy(busy = false, strategyProgress = null)
                }
            }
        }
        // An undispatched coroutine can fail synchronously before assignment.
        // Do not retain its completed job (or captured state) while idle.
        job = started.takeUnless { it.isCompleted }
    }
}
