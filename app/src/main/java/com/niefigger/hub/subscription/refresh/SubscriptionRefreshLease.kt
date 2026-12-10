package com.niefigger.hub.subscription.refresh

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException

/** Non-blocking per-group ownership across the UI and WorkManager processes.
 * Keep the inode stable: deleting/replacing a lock file allows another process
 * to lock a different inode while the first owner is still updating.
 * The OS releases the advisory lock on process death; no stale PID/TTL recovery.
 */
internal class SubscriptionRefreshLease private constructor(
    private val path: String,
    private val handle: RandomAccessFile,
    private val lock: FileLock,
) : Closeable {
    private var closed = false

    override fun close() = synchronized(owners) {
        if (closed) return@synchronized
        closed = true
        try {
            try {
                lock.release()
            } finally {
                handle.close()
            }
        } finally {
            owners.remove(path)
        }
    }

    companion object {
        // POSIX record locks are process-scoped. Opening and closing a second
        // descriptor for the same inode can release the first descriptor's
        // lock, so reject local duplicates before opening any file.
        private val owners = mutableSetOf<String>()

        fun tryAcquire(directory: File, groupId: Long): SubscriptionRefreshLease? =
            synchronized(owners) {
                require(groupId > 0L)
                check(directory.isDirectory && directory.canonicalFile == directory.absoluteFile)
                val file = File(directory, "group-$groupId.lock")
                check(file.canonicalFile == file.absoluteFile)
                val path = file.absolutePath
                if (!owners.add(path)) return@synchronized null

                var acquired = false
                var handle: RandomAccessFile? = null
                try {
                    val opened = RandomAccessFile(file, "rw")
                    handle = opened
                    val lock = try {
                        opened.channel.tryLock()
                    } catch (_: OverlappingFileLockException) {
                        null
                    } ?: return@synchronized null
                    val lease = SubscriptionRefreshLease(path, opened, lock)
                    acquired = true
                    lease
                } finally {
                    if (!acquired) {
                        try { handle?.close() } finally { owners.remove(path) }
                    }
                }
            }
    }
}
