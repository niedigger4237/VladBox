package com.niefigger.hub.ui.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Screen admission only. BackupRestoreGate still owns global restore/service-start exclusion. */
internal class BackupImportState {
    class Ticket internal constructor()
    private enum class Phase { PICKER, READING, CONFIRMING, RESTORING }
    private data class Active(val ticket: Ticket, val phase: Phase)
    private var active by mutableStateOf<Active?>(null)
    private var closed = false
    val busy: Boolean get() = active != null

    fun begin(): Ticket? {
        if (closed || busy) return null
        return Ticket().also { active = Active(it, Phase.PICKER) }
    }

    fun receive(): Ticket? {
        val current = active ?: return null
        if (closed || current.phase != Phase.PICKER) return null
        active = current.copy(phase = Phase.READING)
        return current.ticket
    }

    fun ready(ticket: Ticket): Boolean = advance(ticket, Phase.READING, Phase.CONFIRMING)
    fun confirm(ticket: Ticket): Boolean = advance(ticket, Phase.CONFIRMING, Phase.RESTORING)

    private fun advance(ticket: Ticket, from: Phase, to: Phase): Boolean {
        val current = active ?: return false
        if (closed || current.ticket !== ticket || current.phase != from) return false
        active = current.copy(phase = to)
        return true
    }

    fun cancel(ticket: Ticket): Boolean {
        val current = active ?: return false
        if (current.ticket !== ticket || current.phase == Phase.RESTORING) return false
        active = null
        return true
    }

    fun finish(ticket: Ticket): Boolean {
        if (active?.ticket !== ticket) return false
        active = null
        return true
    }

    // Keep an outstanding picker reserved until its result arrives; never cancel admitted restore.
    fun detachView() {
        val phase = active?.phase
        if (phase == Phase.READING || phase == Phase.CONFIRMING) active = null
    }

    fun close() {
        closed = true
        if (active?.phase != Phase.RESTORING) active = null
    }
}
