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
    fun ticket(name: String) = Ticket(name, read(".srs-epoch"), read(key(name)))
    fun isCurrent(expected: Ticket): Boolean = expected == ticket(expected.name)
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
