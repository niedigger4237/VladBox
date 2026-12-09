package com.niefigger.hub.ui.dashboard

/** Main-thread permission for a visible Activity to restore one traffic history snapshot. */
internal class DashboardHistoryPublication {
    class Ticket internal constructor(
        internal val source: Any,
        internal val binder: Any,
        internal val session: Long,
    )

    var started = false
        private set
    private var pending: Ticket? = null

    fun start() {
        started = true
        pending = null
    }

    fun stop() {
        started = false
        pending = null
    }

    fun invalidate() {
        pending = null
    }

    fun begin(source: Any, binder: Any, session: Long): Ticket? {
        if (!started || session <= 0L) return null
        return Ticket(source, binder, session).also { pending = it }
    }

    fun consume(ticket: Ticket, source: Any, binder: Any?, session: Long, connected: Boolean): Boolean {
        if (pending !== ticket) return false
        pending = null
        return started && connected && ticket.source === source &&
            ticket.binder === binder && ticket.session == session
    }
}
