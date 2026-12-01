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
import kotlinx.coroutines.runInterruptible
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
    initialHealth: RootHealth,
    private val onHealth: suspend (RootHealth) -> Unit,
    private val onTerminal: (RootHealth) -> Boolean,
) {
    private val mutableHealth = MutableStateFlow(initialHealth)
    val health = mutableHealth.asStateFlow()
    private val confirmation = RootHealthConfirmation()
    private var job: Job? = null
    private var closed = false
    private var lastStatus = RootHealth.UNKNOWN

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
        withContext(Dispatchers.Main) { onHealth(state) }
    }

    private suspend fun checkStatus(): Boolean {
        val state = runInterruptible(Dispatchers.IO) { RootDaemon.sessionHealth(pid, mode) }
            .forObserver(serviceControlArmed)
        lastStatus = state
        publish(state)
        if (!confirmation.observe(state)) return false
        val stopped = withContext(Dispatchers.Main) { onTerminal(state) }
        if (!stopped) confirmation.reset()
        return stopped
    }

    private suspend fun observe() {
        // Watch is read-only and independent of the native Service Control
        // policy. Only a session without verified PID must use status alone.
        if (!RootWatchRetryPolicy.canWatch(pid)) {
            while (currentCoroutineContext().isActive) {
                delay(RootWatchRetryPolicy.statusInterval(lastStatus, serviceControlArmed))
                if (checkStatus()) return
            }
            return
        }

        var retryMs = RootWatchRetryPolicy.MIN_RETRY_MS
        while (currentCoroutineContext().isActive) {
            var received = false
            val watchStarted = SystemClock.elapsedRealtime()
            coroutineScope {
                val events = RootWatch.events(binary, pid, mode).produceIn(this)
                try {
                    while (true) {
                        val next = withTimeoutOrNull(if (received) RootWatchRetryPolicy.QUIET_TIMEOUT_MS else RootWatchRetryPolicy.INITIAL_TIMEOUT_MS) {
                            events.receiveCatching().getOrNull()
                        } ?: break
                        // Watch is a hint for terminal states. Only separate
                        // status observations can confirm a crash.
                        val health = next.forObserver(serviceControlArmed)
                        if (health == RootHealth.ABSENT || health == RootHealth.FAILED) break
                        received = true
                        confirmation.reset()
                        publish(health)
                    }
                } finally {
                    events.cancel()
                }
            }
            val duration = SystemClock.elapsedRealtime() - watchStarted
            if (checkStatus()) return
            retryMs = RootWatchRetryPolicy.retryAfter(retryMs, received, duration, serviceControlArmed)
            val until = SystemClock.elapsedRealtime() + retryMs
            while (currentCoroutineContext().isActive) {
                val remaining = until - SystemClock.elapsedRealtime()
                if (remaining <= 0L) break
                // Slow down stable fallback telemetry. Terminal and transition
                // observations still get prompt independent confirmation.
                val interval = RootWatchRetryPolicy.statusInterval(lastStatus, serviceControlArmed)
                delay(minOf(remaining, interval))
                if (checkStatus()) return
            }
        }
    }
}
