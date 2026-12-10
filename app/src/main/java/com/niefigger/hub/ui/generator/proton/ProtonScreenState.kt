package com.niefigger.hub.ui.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.generator.proton.ProtonPresets
import com.niefigger.hub.config.wireguard.ProtonConfExporter
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
    private val convertBatch: suspend (List<ProtonParser.Source>, ProtonConfExporter.Options) -> ProtonStructuredExporter.Batch =
        { input, options ->
            withContext(Dispatchers.Default) {
                val context = currentCoroutineContext()
                ProtonStructuredExporter.convert(input, options) { context.ensureActive() }
            }
        }
) {
    var options by mutableStateOf(initial)
        private set
    var sources by mutableStateOf<List<ProtonParser.Source>>(emptyList())
        private set
    var advanced by mutableStateOf(false)
    var result by mutableStateOf<ProtonStructuredExporter.Batch?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var operationBusy by mutableStateOf(false)
    private var importToken by mutableStateOf<Long?>(null)
    private var importRead: Job? = null
    val importing: Boolean get() = importToken != null
    val busy: Boolean get() = operationBusy || importing
    val canReset: Boolean get() = !operationBusy && !resetRequested &&
        (importing || sources.isNotEmpty() || result != null || error != null)
    var resetRequested by mutableStateOf(false)
        private set
    val isEditing: Boolean get() = result?.outputs.isNullOrEmpty()
    val canConvert: Boolean get() = isEditing && !busy && !resetRequested && sources.isNotEmpty()
    private var operation: Job? = null
    private var operationId = 0L

    var revision = 0L
        private set
    var sourceRevision = 0L
        private set

    private fun invalidate() {
        revision++
        result = null
        error = null
    }

    fun change(next: ProtonConfExporter.Options) {
        options = next
        invalidate()
    }

    fun updateSources(next: List<ProtonParser.Source>) {
        if (sources == next) return
        cancelImport()
        sources = next.toList()
        sourceRevision++
        invalidate()
    }

    /** Allocate a unique token before opening a native picker, not after reading. */
    fun beginImport(): Long? {
        if (busy || resetRequested || !isEditing) return null
        val token = ++sourceRevision
        importToken = token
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
        if (importToken == token) importToken = null
    }

    /** Ignore stale native picker/read callbacks, including after cancellation. */
    fun publishImport(token: Long, next: List<ProtonParser.Source>): Boolean {
        if (!isImportCurrent(token)) return false
        finishImport(token)
        if (next.isNotEmpty()) updateSources(next)
        return true
    }

    fun cancelImport() {
        if (importing) {
            importToken = null
            sourceRevision++
            val activeRead = importRead
            importRead = null
            activeRead?.cancel()
        }
    }

    /** Return to the editor without discarding imported files or options. */
    fun editConfiguration() {
        advanced = true
        invalidate()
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
        invalidate()
    }

    /** Owned by the visible screen; cancel when leaving its composition. */
    fun cancelOperation() {
        operationId++
        val active = operation
        operation = null
        if (operationBusy) revision++
        operationBusy = false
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
                    operation = null
                }
            }
        }
        operation = job.takeUnless { it.isCompleted }
    }

    fun convert(scope: CoroutineScope) {
        if (!canConvert) return
        val snapshot = options
        val input = sources
        val expected = beginConversion()
        launchOperation(scope) { id ->
            try {
                val converted = convertBatch(input, snapshot)
                currentCoroutineContext().ensureActive()
                if (id == operationId) publish(expected, converted)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (id == operationId) fail(expected, e.message ?: "Conversion failed")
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
                if (id == operationId && revision == expected) change(next)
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
        if (revision == expectedRevision) result = batch
    }

    fun fail(expectedRevision: Long, message: String) {
        if (revision == expectedRevision) error = message
    }
}
