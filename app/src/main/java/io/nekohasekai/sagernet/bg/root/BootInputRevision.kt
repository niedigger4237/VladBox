package io.nekohasekai.sagernet.bg.root

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.util.UUID

/**
 * App-owned input generation, independent of the root-owned ready marker.
 * A writer acquires a unique lease before changing inputs. No lock is held
 * across competing Room transactions; capture rejects all live leases.
 * The boot script rejects any pending lease, including an interrupted write.
 */
internal class BootInputRevision(private val directory: File) {
    private val revision get() = File(directory, "revision")
    private val pattern = Regex("[0-9a-f-]{36}")

    companion object {
        // Closing a second channel for the same inode may release POSIX
        // process locks. Never open an active lease owned by this JVM.
        private val localLeases = mutableSetOf<String>()
    }

    val tracked: Boolean get() = directory.exists()

    private fun prepare() {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        check(directory.canonicalFile == directory.absoluteFile)
    }

    private fun rotate(): String {
        val token = UUID.randomUUID().toString()
        val tmp = File.createTempFile(".revision-", ".tmp", directory)
        try {
            RandomAccessFile(tmp, "rw").use {
                it.writeBytes(token + "\n")
                it.fd.sync()
            }
            check(tmp.renameTo(revision)) { "Cannot invalidate ROOT boot snapshot" }
            return token
        } finally {
            tmp.delete()
        }
    }

    private fun read(): String? = runCatching {
        revision.readText().trim().takeIf { pattern.matches(it) }
    }.getOrNull()

    private fun noPending(recover: Boolean): Boolean {
        val entries = directory.listFiles() ?: return false
        for (file in entries.filter { it.name.startsWith("pending-") }) {
            if (!recover) return false
            // A crashed process releases its lease. Its revision was already
            // invalidated before the mutation, so recovery may remove the lease.
            val removed = try {
                synchronized(localLeases) {
                    if (file.absolutePath in localLeases) return false
                }
                if (!file.exists()) continue
                RandomAccessFile(file, "rw").use { handle ->
                    val lock = handle.channel.tryLock() ?: return false
                    lock.use { file.delete() || !file.exists() }
                }
            } catch (_: OverlappingFileLockException) {
                false
            } catch (_: Exception) {
                false
            }
            if (!removed) return false
        }
        return true
    }

    fun capture(): String? = runCatching {
        prepare()
        if (!noPending(recover = true)) return null
        val before = read() ?: rotate()
        if (noPending(recover = false) && read() == before) before else null
    }.getOrNull()

    fun matches(token: String?): Boolean =
        token != null && read() == token && noPending(recover = false) && read() == token

    fun <T> change(block: () -> T): T = changeIf({ true }, block)

    fun <T> changeIf(changed: () -> Boolean, block: () -> T): T {
        if (!tracked) return block()
        prepare()
        val tmp = File.createTempFile(".lease-", ".tmp", directory)
        val pending = File(directory, "pending-" + UUID.randomUUID())
        try {
            RandomAccessFile(tmp, "rw").use { handle ->
                handle.channel.lock().use {
                    synchronized(localLeases) {
                        localLeases.add(pending.absolutePath)
                    }
                    try {
                        check(tmp.renameTo(pending)) { "Cannot fence ROOT boot input change" }
                        if (changed()) rotate()
                        return block()
                    } finally {
                        pending.delete()
                        synchronized(localLeases) { localLeases.remove(pending.absolutePath) }
                    }
                }
            }
        } finally {
            tmp.delete()
        }
    }
}
