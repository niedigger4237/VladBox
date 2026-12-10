package com.niefigger.hub.ui.recovery

/** UI-only ownership of discovery and explicit recovery confirmation. */
internal class RootRecoveryPublication {
    class Ticket internal constructor(
        internal val source: Any,
        internal val binder: Any,
        internal val profile: Long,
        internal val mode: String,
    )

    var resumed = false
        private set
    private var current: Ticket? = null

    fun resume() { resumed = true }

    fun pause() {
        resumed = false
        invalidate()
    }

    fun invalidate() { current = null }

    fun begin(source: Any, binder: Any, profile: Long, mode: String): Ticket? {
        if (!resumed || current != null) return null
        return Ticket(source, binder, profile, mode).also { current = it }
    }

    fun accepts(ticket: Ticket, source: Any, binder: Any?, profile: Long, mode: String, idle: Boolean): Boolean =
        resumed && current === ticket && idle && ticket.source === source &&
            ticket.binder === binder && ticket.profile == profile && ticket.mode == mode

    fun finish(ticket: Ticket): Boolean {
        if (current !== ticket) return false
        current = null
        return true
    }
}
