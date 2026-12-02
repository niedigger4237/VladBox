package io.nekohasekai.sagernet.database

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream

/** Caller owns the asset mutation fence. All old bytes are durable before
 * publishing a prepared journal. A committed journal is never rolled back. */
internal class SrsFileTransaction(
    private val directory: File,
    private val syncDirectory: (File) -> Unit,
    private val readDeleted: (String) -> Boolean,
    private val restoreDeleted: (Map<String, Boolean>) -> Unit
) {
    private val stage get() = File(directory, ".srs-txn-stage")
    private val active get() = File(directory, ".srs-txn-active")
    private val done get() = File(directory, ".srs-txn-done")
    private val namePattern = Regex("[A-Za-z0-9][A-Za-z0-9._!-]{0,220}")
    private fun safe(parent: File, name: String): File {
        require(namePattern.matches(name) && name.length <= 221)
        return File(parent, name).also {
            check(it.canonicalFile == it.absoluteFile && (!it.exists() || it.isFile)) { "Unsafe SRS transaction file" }
        }
    }
    private fun asset(name: String): File {
        require(name.endsWith(".srs", true) || name.endsWith(".source-url.txt") || name.endsWith(".version.txt"))
        return safe(directory, name)
    }
    private fun checkDir(dir: File) {
        check(dir.canonicalFile == dir.absoluteFile && dir.isDirectory) { "Unsafe SRS journal" }
    }
    private fun clear(dir: File) {
        if (!dir.exists()) return
        checkDir(dir)
        for (file in requireNotNull(dir.listFiles())) {
            check(file.canonicalFile == file.absoluteFile && file.isFile && file.delete()) { "Cannot clean SRS journal" }
        }
        check(dir.delete()) { "Cannot remove SRS journal" }
        syncDirectory(directory)
    }
    private fun copySync(from: File, to: File) {
        from.inputStream().use { input ->
            FileOutputStream(to).use { output -> input.copyTo(output); output.fd.sync() }
        }
    }
    private fun publishCopy(from: File, target: File, temporary: File) {
        copySync(from, temporary)
        check(temporary.renameTo(target)) { "Cannot restore SRS file" }
    }
    private data class Previous(val name: String, val existed: Boolean)
    private data class Journal(val files: List<Previous>, val deleted: Map<String, Boolean>)

    private fun read(dir: File): Journal {
        checkDir(dir)
        return DataInputStream(safe(dir, "manifest").inputStream().buffered()).use { input ->
            require(input.readInt() == 1)
            val count = input.readInt()
            require(count in 0..24576)
            val files = List(count) { Previous(input.readUTF(), input.readBoolean()) }
            require(files.map { it.name }.distinct().size == count)
            files.forEach { asset(it.name) }
            val flags = input.readInt()
            require(flags in 0..16384)
            val deleted = linkedMapOf<String, Boolean>()
            repeat(flags) {
                val name = input.readUTF()
                require(name.endsWith(".srs", true))
                asset(name)
                require(deleted.put(name, input.readBoolean()) == null)
            }
            require(input.read() == -1)
            Journal(files, deleted)
        }
    }

    fun recover() {
        // An incomplete preparation cannot have modified a live file.
        clear(stage)
        // A previous commit rename may have succeeded before fsync failed.
        // Make the visible done name durable before discarding rollback bytes.
        if (done.exists()) syncDirectory(directory)
        clear(done)
        if (!active.exists()) return
        val journal = read(active)
        // Check every backup before changing any live file.
        journal.files.forEachIndexed { i, old ->
            if (old.existed) check(safe(active, "old-$i").isFile) { "Missing SRS rollback data" }
        }
        for ((i, old) in journal.files.withIndex()) {
            val target = asset(old.name)
            if (old.existed) publishCopy(safe(active, "old-$i"), target, safe(active, "restore-$i"))
            else check(target.delete() || !target.exists()) { "Cannot roll back SRS file" }
        }
        if (journal.deleted.isNotEmpty()) restoreDeleted(journal.deleted)
        syncDirectory(directory)
        finish()
    }

    private fun finish() {
        // The rename is the commit/rollback-complete boundary. Keep backups
        // until the parent directory has been synced.
        check(active.renameTo(done)) { "Cannot finish SRS journal" }
        syncDirectory(directory)
        // Cleanup failure after the boundary must not cause a rollback.
        runCatching { clear(done) }
    }

    fun <T> run(names: Collection<String>, deletionNames: Collection<String>, change: () -> T): T {
        recover()
        val files = names.distinct().map { Previous(it, asset(it).exists()) }
        val deleted = deletionNames.distinct().associateWith {
            require(it.endsWith(".srs", true))
            asset(it)
            readDeleted(it)
        }
        require(files.size <= 24576 && deleted.size <= 16384)
        check(stage.mkdir()) { "Cannot prepare SRS journal" }
        try {
            for ((i, old) in files.withIndex()) {
                if (old.existed) copySync(asset(old.name), safe(stage, "old-$i"))
            }
            FileOutputStream(safe(stage, "manifest")).use { file ->
                val output = DataOutputStream(file)
                output.writeInt(1)
                output.writeInt(files.size)
                files.forEach { output.writeUTF(it.name); output.writeBoolean(it.existed) }
                output.writeInt(deleted.size)
                deleted.forEach { (name, value) -> output.writeUTF(name); output.writeBoolean(value) }
                output.flush()
                file.fd.sync()
            }
            syncDirectory(stage)
            check(stage.renameTo(active)) { "Cannot prepare SRS rollback" }
            syncDirectory(directory)
        } catch (e: Exception) {
            // No mutation ran yet. A published journal remains recoverable.
            runCatching { clear(stage) }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
        try {
            val result = change()
            syncDirectory(directory)
            finish()
            return result
        } catch (e: Exception) {
            // If the commit rename already happened, never undo it.
            if (active.exists()) runCatching { recover() }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
    }
}
