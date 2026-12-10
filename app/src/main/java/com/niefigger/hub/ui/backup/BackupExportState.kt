package com.niefigger.hub.ui.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File

/** Main-thread ownership of one export, through preparation, picker and destination write. */
internal class BackupExportState {
    class Ticket internal constructor()
    class Destination internal constructor(val ticket: Ticket, val file: File)

    private var active by mutableStateOf<Ticket?>(null)
    private var pending: Destination? = null
    private var writing = false
    private var closed = false
    val busy: Boolean get() = active != null

    fun begin(): Ticket? {
        if (closed || busy) return null
        return Ticket().also { active = it }
    }

    fun owns(ticket: Ticket): Boolean = !closed && active === ticket

    fun awaitDestination(ticket: Ticket, file: File): Boolean {
        if (!owns(ticket) || pending != null || writing) return false
        pending = Destination(ticket, file)
        return true
    }

    fun takeDestination(): Destination? {
        val request = pending ?: return null
        pending = null
        writing = true
        return request
    }

    fun finish(ticket: Ticket): Boolean {
        if (!owns(ticket) || pending != null) return false
        writing = false
        active = null
        return true
    }

    /** Return only the picker-owned file; a running writer owns its own cleanup. */
    fun close(): File? {
        val file = pending?.file
        pending = null
        closed = true
        active = null
        writing = false
        return file
    }
}
