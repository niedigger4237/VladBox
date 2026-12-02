package io.nekohasekai.sagernet.database

import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Used only under the stable asset mutation lock. Revisions deliberately
 * survive rollback: an attempted intervening mutation invalidates stale work. */
internal class SrsRevisionFence(private val directory: File, private val syncDirectory: (File) -> Unit) {
    data class Ticket(val name: String, val epoch: String?, val revision: String?)
    private fun key(name: String): String {
        require(BackupAssets.validName(name))
        return ".srs-rev-" + name.substringBeforeLast('.')
    }
    private fun read(key: String): String? {
        val file = File(directory, key)
        check(file.canonicalFile == file.absoluteFile)
        if (!file.exists()) return null
        check(file.isFile && file.length() == 36L) { "Invalid SRS revision" }
        return UUID.fromString(file.readText()).toString()
    }
    private fun bump(key: String) {
        val target = File(directory, key)
        check(target.canonicalFile == target.absoluteFile)
        val temp = File.createTempFile(".srs-revision-", ".tmp", directory)
        try {
            FileOutputStream(temp).use {
                it.write(UUID.randomUUID().toString().toByteArray(Charsets.US_ASCII))
                it.fd.sync()
            }
            check(temp.renameTo(target)) { "Cannot advance SRS revision" }
            syncDirectory(directory)
        } finally { temp.delete() }
    }
    /** Issue an actual nonce even for a missing file. Absence is never a
     * valid admission, otherwise deleting a marker could revive an old
     * ticket with a null revision (absent -> installed -> absent). */
    fun ticket(name: String): Ticket {
        val marker = key(name)
        if (read(marker) == null) bump(marker)
        return Ticket(name, read(".srs-epoch"), checkNotNull(read(marker)))
    }

    // Read only: checking a stale ticket must not recreate a deleted marker.
    fun isCurrent(expected: Ticket): Boolean =
        expected.revision != null &&
            expected.epoch == read(".srs-epoch") &&
            expected.revision == read(key(expected.name))

    /** Call only after committed deletion, under the mutation lock. */
    fun removeDeleted(name: String) {
        val marker = File(directory, key(name))
        check(marker.canonicalFile == marker.absoluteFile)
        if (!marker.exists()) return
        check(marker.isFile && marker.delete()) { "Cannot remove SRS revision" }
        syncDirectory(directory)
    }

    /** Remove orphan markers left by older versions, interrupted cleanup,
     * or a backup replacement. Keep every marker with a matching asset
     * stem, including case variants of the SRS extension. */
    fun pruneOrphans() {
        val files = requireNotNull(directory.listFiles())
        val liveStems = files.asSequence()
            .filter { BackupAssets.validName(it.name) }
            .map { it.name.substringBeforeLast('.') }.toSet()
        var removed = false
        try {
            for (file in files) {
                if (!file.name.startsWith(".srs-rev-")) continue
                val stem = file.name.removePrefix(".srs-rev-")
                if (stem in liveStems || !BackupAssets.validName("$stem.srs")) continue
                // Ignore unexpected objects; never follow a symlink.
                if (!file.isFile || file.canonicalFile != file.absoluteFile) continue
                if (file.delete()) removed = true
            }
        } finally {
            if (removed) syncDirectory(directory)
        }
    }
    // Separate cache epoch: an unrelated asset must not invalidate pending
    // downloads, but an old DNS disk namespace must never be reused (A-B-A).
    fun cacheEpoch(): String = read(".srs-cache-epoch") ?: "initial"
    fun sourceChanged(name: String) = bump(key(name))
    fun changed(name: String) {
        bump(".srs-cache-epoch")
        bump(key(name))
    }
    fun replacedAll() {
        bump(".srs-cache-epoch")
        bump(".srs-epoch")
    }
}
