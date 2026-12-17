package com.niefigger.hub.bg

import com.niefigger.hub.NieFiggerHub
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Two stable, private file locks coordinate the main and :bg processes.
 * A test holds a shared drain lock through native/plugin cleanup. Startup
 * holds the exclusive turnstile first, then waits for the drain lock. This
 * prevents queued mass tests from continually overtaking VPN startup.
 * Never delete or rename these lock files while a process is alive.
 */
internal object VpnTestStartupBarrier {
    val gate by lazy {
        VpnTestProcessGate(File(NieFiggerHub.application.noBackupFilesDir, "vpn-test-barrier"))
    }
}

internal class VpnTestProcessGate(private val directory: File) {
    private val monitor = Any()
    private var turnHeld = false
    private var testCount = 0
    private var sharedDrain: Closeable? = null

    private fun once(block: () -> Unit): Closeable {
        val closed = AtomicBoolean()
        return Closeable { if (closed.compareAndSet(false, true)) block() }
    }

    // All file-lock acquisitions are nonblocking; no Main-thread lock wait.
    // Local bookkeeping avoids Java overlapping locks and reopening a file
    // whose POSIX lock is already owned by this process.
    private fun tryFileLock(name: String, shared: Boolean): Closeable? {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) {
            "Cannot create VPN URL Test barrier directory"
        }
        val file = RandomAccessFile(File(directory, name), "rw")
        try {
            val lock = try {
                file.channel.tryLock(0L, Long.MAX_VALUE, shared)
            } catch (_: OverlappingFileLockException) {
                null
            }
            if (lock != null) return once {
                try { lock.release() } finally { file.close() }
            }
        } catch (e: Throwable) {
            file.close()
            throw e
        }
        file.close()
        return null
    }

    private fun tryTurn(): Closeable? = synchronized(monitor) {
        if (turnHeld) return@synchronized null
        val lock = tryFileLock("admission.lock", false) ?: return@synchronized null
        turnHeld = true
        once {
            synchronized(monitor) {
                try { lock.close() } finally { turnHeld = false }
            }
        }
    }

    internal fun tryTest(): Closeable? = synchronized(monitor) {
        val turn = tryTurn() ?: return@synchronized null
        turn.use {
            if (testCount == 0) {
                sharedDrain = tryFileLock("drain.lock", true) ?: return@synchronized null
            }
            testCount++
            once {
                synchronized(monitor) {
                    check(testCount > 0)
                    testCount--
                    if (testCount == 0) {
                        val lock = sharedDrain
                        sharedDrain = null
                        lock?.close()
                    }
                }
            }
        }
    }

    suspend fun acquireTest(): Closeable {
        while (true) {
            currentCoroutineContext().ensureActive()
            tryTest()?.let { return it }
            delay(25)
        }
    }

    suspend fun acquireStartup(timeoutMs: Long = 15_000): Closeable {
        require(timeoutMs > 0)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        suspend fun waitForRetry() {
            if (System.nanoTime() - deadline >= 0) {
                throw IOException("VPN startup blocked by unfinished URL Test cleanup")
            }
            delay(25)
        }
        var turn: Closeable? = null
        try {
            while (turn == null) {
                currentCoroutineContext().ensureActive()
                turn = tryTurn()
                if (turn == null) waitForRetry()
            }
            val acquiredTurn = checkNotNull(turn)
            while (true) {
                currentCoroutineContext().ensureActive()
                val drain = synchronized(monitor) {
                    if (testCount != 0) null else tryFileLock("drain.lock", false)
                }
                if (drain != null) {
                    val lease = once {
                        try { drain.close() } finally { acquiredTurn.close() }
                    }
                    turn = null // transfer ownership without a suspension
                    return lease
                }
                waitForRetry()
            }
        } finally {
            turn?.close()
        }
    }
}
