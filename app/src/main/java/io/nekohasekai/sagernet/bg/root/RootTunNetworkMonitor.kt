package io.nekohasekai.sagernet.bg.root

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.nekohasekai.sagernet.ktx.Logs
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Core-managed TUN and daemon-managed root modes use verified downstream snapshots.
 * Let native reconciliation handle address/link events that do not change
 * the published config; restart only for a stable configuration change.
 */
internal class RootTunNetworkMonitor(
    private val mode: RootDaemon.Mode,
    @Volatile private var applied: RootDaemon.DownstreamSnapshot,
    private val supervisorPid: Int,
    initialHealth: RootHealth,
    private val restart: (RootDaemon.DownstreamSnapshot) -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private val monitor = TetherNetworkMonitor { reason -> request(reason) }
    private var pending: ScheduledFuture<*>? = null
    private val watchdog = RootTetherWatchdog { epoch ->
        val future = worker.scheduleWithFixedDelay(
            { watchdogTick(epoch) },
            RootTetherWatchdog.INTERVAL_SECONDS,
            RootTetherWatchdog.INTERVAL_SECONDS,
            TimeUnit.SECONDS,
        )
        val cancel: () -> Unit = { future.cancel(false) }
        cancel
    }
    @Volatile private var closed = false
    @Volatile private var restartPending = false
    private val healthGate = RootTetherHealthGate(initialHealth)
    private var candidate: RootDaemon.DownstreamSnapshot? = null
    private var candidateSince = 0L

    companion object {
        // A previous session may still be unwinding a bounded root command.
        // Reuse one worker across sessions instead of allocating another thread.
        private val worker by lazy {
            ScheduledThreadPoolExecutor(1) { task ->
                Thread(task, "root-tether-network").apply { isDaemon = true }
            }.apply {
                removeOnCancelPolicy = true
                setKeepAliveTime(30L, TimeUnit.SECONDS)
            }
        }
        // Across service instances: avoid a restart storm while Android reconfigures the hotspot.
        private const val CONFIRM_MS = 1200L
        private const val MIN_RESTART_INTERVAL_MS = 10000L
        private var lastRestart = -MIN_RESTART_INTERVAL_MS // main thread only
    }

    @Synchronized
    fun start() {
        if (closed) return
        monitor.start()
        watchdog.update(healthGate.runningEpoch())
        request("initial")
    }

    @Synchronized
    private fun watchdogTick(epoch: Long) {
        if (!closed && watchdog.accepts(epoch) && healthGate.permits(epoch)) {
            request("watchdog")
        }
    }

    /** Native state changes are delivered on Main by the session observer.
     * Invalidate queued confirmations on every change, including UNKNOWN.
     * A resumed cycle must take a fresh downstream snapshot. */
    @Synchronized
    fun onServiceHealth(health: RootHealth) {
        if (closed || !healthGate.update(health)) return
        requestId++
        pending?.cancel(false)
        pending = null
        restartPending = false
        // Keep network callbacks registered. Only the periodic fallback
        // is disarmed while no verified RUNNING epoch exists.
        watchdog.update(healthGate.runningEpoch())
        if (health == RootHealth.RUNNING) request("service control resumed", 0)
    }

    private fun ownsSession(): Boolean =
        !closed && supervisorPid > 0 && RootDaemon.startedSupervisorPid == supervisorPid &&
            RootDaemon.appliedDownstreams === applied

    private var candidateEpoch = -1L
    private var requestId = 0L

    private fun canReconcile(epoch: Long): Boolean =
        ownsSession() && healthGate.permits(epoch)

    private fun freshRunning(epoch: Long): Boolean =
        canReconcile(epoch) && RootDaemon.sessionHealth(supervisorPid, mode.wire) == RootHealth.RUNNING &&
            canReconcile(epoch)

    @Synchronized
    private fun request(reason: String, delay: Long = 750) {
        val epoch = healthGate.runningEpoch() ?: return
        if (closed || restartPending || pending != null) return
        val id = ++requestId
        pending = worker.schedule({
            val accepted = synchronized(this) {
                if (requestId != id) false
                else {
                    pending = null
                    canReconcile(epoch)
                }
            }
            if (accepted && !restartPending) {
                try { reconcile(reason, epoch) } catch (e: Exception) {
                    candidate = null
                    Logs.w(e)
                }
            }
        }, delay, TimeUnit.MILLISECONDS)
    }

    private fun reconcile(reason: String, epoch: Long) {
        // Cached observer state avoids ROOT calls while Waiting; fresh status
        // is still mandatory before mutation or a restart.
        if (candidateEpoch != epoch) {
            candidate = null
            candidateEpoch = epoch
        }
        if (!freshRunning(epoch)) {
            candidate = null
            return
        }
        val observed = RootDaemon.resolveDownstreams(
            mode, requireReliable = true, ipv6 = applied.serviceIpv6,
            allowIdleFastPath = applied.names.isEmpty(),
        )
        if (!canReconcile(epoch)) {
            candidate = null
            return
        }
        RootDaemon.reconcileTetherRules(mode, applied, observed, supervisorPid)
        if (observed == null || !applied.requiresRestart(mode, observed)) {
            candidate = null
            return
        }
        if (candidate?.requiresRestart(mode, observed) != false) {
            // A transient interface/address change must not cause a restart.
            candidate = observed
            candidateSince = SystemClock.elapsedRealtime()
            request("confirm downstream change", CONFIRM_MS)
            return
        }
        val remaining = CONFIRM_MS - (SystemClock.elapsedRealtime() - candidateSince)
        if (remaining > 0) {
            request("confirm downstream change", remaining)
            return
        }
        candidate = null
        // Do not undo a stop initiated by asteriskd's own service-control policy.
        if (!freshRunning(epoch)) return
        when (RootDaemon.tryRefreshTether(mode, applied, observed)) {
            RootDaemon.TetherRefreshResult.APPLIED -> {
                applied = observed
                request("verify hot downstream refresh", 1500)
                return
            }
            RootDaemon.TetherRefreshResult.DEFERRED -> {
                // Policy may be about to pause; never force a restart from an
                // uncertain transaction. Retry on a later stable running epoch.
                request("deferred hot downstream refresh", 15000)
                return
            }
            RootDaemon.TetherRefreshResult.FALLBACK -> Unit
        }
        if (!freshRunning(epoch)) return
        synchronized(this) {
            // Do not let an old worker mark a replacement running epoch busy
            // after the observer has already invalidated its restart.
            if (!canReconcile(epoch)) return
            restartPending = true
        }
        Logs.i("ROOT ${mode.wire} downstream changed: $applied -> $observed ($reason)")
        main.post {
            if (canReconcile(epoch)) {
                val cooldown = MIN_RESTART_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastRestart)
                if (cooldown > 0) {
                    restartPending = false
                    request("restart cooldown", cooldown)
                } else if (restart(observed)) {
                    lastRestart = SystemClock.elapsedRealtime()
                } else {
                    restartPending = false
                    request("restart deferred", 1500)
                }
            }
        }
    }

    @Synchronized
    fun close() {
        closed = true
        monitor.close()
        requestId++
        pending?.cancel(false)
        watchdog.close()
        pending = null
        // An in-flight task may finish, but closed/epoch checks reject its
        // results. The next session reuses this single worker.
    }
}
