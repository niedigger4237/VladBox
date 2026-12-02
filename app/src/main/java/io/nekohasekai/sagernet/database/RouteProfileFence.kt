package io.nekohasekai.sagernet.database

import java.io.File
import java.io.RandomAccessFile

/** Stable inode and reentrant JVM monitor. A route mutation is short and
 * synchronous; the kernel releases its lock on process death. */
internal class RouteProfileFence(private val file: File) {
    private var held = false

    @Synchronized
    fun <T> withLock(block: () -> T): T {
        if (held) return block()
        check(file.canonicalFile == file.absoluteFile)
        return RandomAccessFile(file, "rw").use { handle ->
            handle.channel.lock().use {
                held = true
                try { block() } finally { held = false }
            }
        }
    }
}
