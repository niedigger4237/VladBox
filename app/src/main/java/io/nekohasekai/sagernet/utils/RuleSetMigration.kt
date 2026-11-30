package io.nekohasekai.sagernet.utils

import java.io.File
import java.io.IOException

/** Copies only installed SRS files and their metadata. Source order matters:
 * prefer current private assets to the older external-storage directory.
 * Never overwrite a new-layout file, follow a symlink, or revive a deletion.
 * Legacy copies remain readable by existing native boot snapshots. */
internal object RuleSetMigration {
    fun copyMissing(sources: List<File>, destination: File, deleted: (String) -> Boolean) {
        require(destination.isDirectory && destination.canonicalFile == destination.absoluteFile)
        for (sourceDir in sources) {
            if (!sourceDir.isDirectory) continue
            val canonical = sourceDir.canonicalFile
            if (canonical == destination) continue
            val entries = canonical.listFiles() ?: throw IOException("Cannot list legacy rule sets")
            for (source in entries.sortedBy { it.name }) {
                val name = source.name
                if (!name.endsWith(".srs", ignoreCase = true) || deleted(name) ||
                    !regularChild(source, canonical)) continue
                val target = File(destination, name)
                if (target.exists()) {
                    check(regularChild(target, destination)) { "Invalid installed SRS: $name" }
                    continue
                }
                // Metadata belongs to the same source as the SRS. Copy it
                // first; a retry after interruption can finish the binary.
                val stem = source.nameWithoutExtension
                for (suffix in listOf(".version.txt", ".source-url.txt")) {
                    val metadata = File(canonical, stem + suffix)
                    if (regularChild(metadata, canonical)) copyAtomic(metadata, File(destination, metadata.name))
                }
                // A partial or corrupt legacy binary must not become the
                // authoritative file in the new directory.
                val valid = source.inputStream().use {
                    it.read() == 0x53 && it.read() == 0x52 && it.read() == 0x53
                }
                check(valid) { "Invalid legacy SRS: $name" }
                copyAtomic(source, target)
            }
            val version = File(canonical, "rule-set.version.txt")
            if (regularChild(version, canonical)) copyAtomic(version, File(destination, version.name))
        }
    }

    private fun regularChild(file: File, parent: File): Boolean =
        file.isFile && file.canonicalFile == File(parent, file.name) && file.length() > 0L

    private fun copyAtomic(source: File, target: File) {
        if (target.exists()) return
        require(target.canonicalFile == target.absoluteFile) { "Unsafe rule-set destination" }
        val temporary = File.createTempFile(".srs-migrate-", ".tmp", target.parentFile)
        try {
            val expected = source.length()
            source.inputStream().use { input ->
                temporary.outputStream().use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            check(expected > 0L && temporary.length() == expected && source.length() == expected) {
                "Incomplete migration of ${source.name}"
            }
            check(temporary.renameTo(target)) { "Cannot install migrated ${source.name}" }
        } finally { temporary.delete() }
    }
}
