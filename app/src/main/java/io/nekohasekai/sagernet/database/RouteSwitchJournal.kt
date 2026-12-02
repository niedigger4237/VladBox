package io.nekohasekai.sagernet.database

import java.io.File
import java.io.FileOutputStream

/** A single undo record. All access is under RouteProfileFence, including
 * recovery. An unpublished temp file cannot authorize any database writes. */
internal class RouteSwitchJournal(
    private val file: File,
    private val syncDirectory: () -> Unit
) {
    private val temporary get() = File(file.path + ".tmp")
    private val header = "route-switch-v1\n"

    fun read(): String? {
        if (temporary.exists()) check(temporary.delete()) { "Cannot remove incomplete route journal" }
        if (!file.exists()) return null
        check(file.isFile) { "Invalid routing switch journal" }
        val record = file.readText(Charsets.UTF_8)
        require(record.startsWith(header) && record.length > header.length) { "Invalid routing switch journal" }
        return record.removePrefix(header)
    }

    fun prepare(previous: String) {
        check(!file.exists()) { "Routing switch recovery is pending" }
        require(previous.isNotBlank())
        try {
            FileOutputStream(temporary).use {
                it.write((header + previous).toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            check(temporary.renameTo(file)) { "Cannot publish routing switch journal" }
            syncDirectory()
        } finally {
            temporary.delete()
        }
    }

    fun clear() {
        check(file.delete() || !file.exists()) { "Cannot clear routing switch journal" }
        syncDirectory()
    }
}
