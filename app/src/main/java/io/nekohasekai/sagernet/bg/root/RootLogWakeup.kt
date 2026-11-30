package io.nekohasekai.sagernet.bg.root

import android.os.FileObserver
import android.os.SystemClock
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** The log directory belongs to the app UID. Android's shared FileObserver
 * thread now replaces the extra su/inotifyd process. Missed events are only
 * a latency issue: the reader still reconciles periodically. */
internal class RootLogWakeup(private val directory: String, private val names: Set<String>) {
    private var observer: FileObserver? = null
    private var closed = false
    private val signal = Semaphore(0)
    @Volatile var hasEvents = false
        private set

    @Suppress("DEPRECATION")
    @Synchronized fun start() {
        if (closed || observer != null) return
        val mask = FileObserver.MODIFY or FileObserver.CLOSE_WRITE or FileObserver.ATTRIB or
            FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or
            FileObserver.MOVED_TO or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF
        try {
            val watch = object : FileObserver(directory, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (event and (FileObserver.DELETE_SELF or FileObserver.MOVE_SELF) != 0) {
                        hasEvents = false
                    }
                    if (RootLogWakeupPolicy.matches(event, path, names) && signal.availablePermits() == 0) {
                        signal.release()
                    }
                }
            }
            observer = watch
            watch.startWatching()
            hasEvents = true
        } catch (_: Exception) {
            close()
        } catch (_: OutOfMemoryError) {
            close()
        }
    }

    fun awaitChange(timeoutMs: Long) {
        val at = SystemClock.elapsedRealtime()
        if (signal.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) {
            val remaining = 1500L - (SystemClock.elapsedRealtime() - at)
            if (remaining > 0) Thread.sleep(remaining)
            signal.drainPermits()
        }
    }

    @Synchronized fun close() {
        closed = true
        hasEvents = false
        runCatching { observer?.stopWatching() }
        observer = null
    }
}

internal object RootLogWakeupPolicy {
    fun matches(event: Int, path: String?, names: Set<String>): Boolean {
        if (event and (FileObserver.DELETE_SELF or FileObserver.MOVE_SELF) != 0) return true
        val changes = FileObserver.MODIFY or FileObserver.CLOSE_WRITE or FileObserver.ATTRIB or
            FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or FileObserver.MOVED_TO
        return event and changes != 0 && path in names
    }

    fun delayMs(failedPolls: Int, received: Boolean, idlePolls: Int, observing: Boolean): Long =
        when {
            failedPolls > 0 -> (1500L shl failedPolls.coerceAtMost(5)).coerceAtMost(30_000L)
            received -> 1500L
            observing -> 30_000L
            else -> RootIdlePolling.logDelayMs(idlePolls)
        }
}
