package com.niefigger.hub.ui.assets

/** Main-thread screen admission only; BackupAssets still owns storage locks and revision tickets. */
internal class AssetOperationAdmission {
    class Ticket internal constructor(internal val fileName: String?)
    private var exclusive: Ticket? = null
    private val files = mutableMapOf<String, Ticket>()

    val busy: Boolean get() = exclusive != null || files.isNotEmpty()
    val exclusiveActive: Boolean get() = exclusive != null

    fun isUpdating(name: String): Boolean = name in files

    fun beginExclusive(): Ticket? {
        if (busy) return null
        return Ticket(null).also { exclusive = it }
    }

    fun beginFile(name: String): Ticket? {
        if (exclusive != null || name in files) return null
        return Ticket(name).also { files[name] = it }
    }

    fun finish(ticket: Ticket): Boolean {
        val name = ticket.fileName
        if (name == null) {
            if (exclusive !== ticket) return false
            exclusive = null
        } else {
            if (files[name] !== ticket) return false
            files.remove(name)
        }
        return true
    }
}
