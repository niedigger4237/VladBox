package io.nekohasekai.sagernet.bg.root

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Exactly one observer per app-owned ROOT session. Native policy remains the
 * sole owner of automated traffic start/stop. The observer only reports
 * verified state and confirmed terminal status to the service lifecycle. */
internal class RootServiceObserver(
    private val binary: File,
    private val pid: Int,
    private val mode: String,
    private val serviceControlArmed: Boolean,
    private val onHealth: suspend (RootHealth) -> Unit,
    private val onTerminal: (RootHealth) -> Boolean,
) {
    private val mutableHealth = MutableStateFlow(RootHealth.UNKNOWN)
    val health = mutableHealth.asStateFlow()
    private val confirmation = RootHealthConfirmation()
    private var job: Job? = null
    private var closed = false

    // The service lifecycle calls start/stop on Main. A closed instance is
    // never restarted or shared with the next ROOT session.
    fun start(scope: CoroutineScope) {
        if (closed || job != null) return
        job = scope.launch(Dispatchers.IO) { observe() }
    }

    fun stop(): Job? {
        closed = true
        return job?.also { it.cancel() }
    }

    private suspend fun publish(state: RootHealth) {
        if (mutableHealth.value == state) return
        mutableHealth.value = state
        if (state == RootHealth.RUNNING || state == RootHealth.INACTIVE)
            withContext(Dispatchers.Main) { onHealth(state) }
    }

    private suspend fun checkStatus(): Boolean {
        val state = RootDaemon.sessionHealth(pid, mode)
        publish(state)
        if (!confirmation.observe(state)) return false
        val stopped = withContext(Dispatchers.Main) { onTerminal(state) }
        if (!stopped) confirmation.reset()
        return stopped
    }

    private suspend fun observe() {
        if (!serviceControlArmed || pid <= 0) {
            while (currentCoroutineContext().isActive) {
                delay(if (serviceControlArmed) 2_000L else 10_000L)
                if (checkStatus()) return
            }
            return
        }

        var retryMs = 2_000L
        while (currentCoroutineContext().isActive) {
            var received = false
            coroutineScope {
                val events = RootWatch.events(binary, pid, mode).produceIn(this)
                try {
                    while (true) {
                        val next = withTimeoutOrNull(if (received) 130_000L else 8_000L) {
                            events.receiveCatching().getOrNull()
                        } ?: break
                        received = true
                        // Watch is a hint for terminal states. Only separate
                        // status observations can confirm a crash.
                        if (next == RootHealth.ABSENT || next == RootHealth.FAILED) break
                        confirmation.reset()
                        publish(next)
                    }
                } finally {
                    events.cancel()
                }
            }
            if (checkStatus()) return
            if (received) retryMs = 2_000L
            val until = SystemClock.elapsedRealtime() + retryMs
            do {
                delay(2_000L)
                if (checkStatus()) return
            } while (SystemClock.elapsedRealtime() < until)
            if (!received) retryMs = (retryMs * 2).coerceAtMost(60_000L)
        }
    }
}
