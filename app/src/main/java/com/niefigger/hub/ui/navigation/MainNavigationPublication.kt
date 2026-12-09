package com.niefigger.hub.ui.navigation

/** Main-thread admission and latest committed destination publication. */
internal class MainNavigationPublication {
    class Ticket internal constructor()

    private var pending: Ticket? = null
    private var closed = false

    val hasPending: Boolean get() = pending != null

    fun begin(allowed: Boolean): Ticket? {
        if (closed || !allowed) return null
        return Ticket().also { pending = it }
    }

    fun complete(ticket: Ticket, displayed: Boolean): Boolean {
        if (closed || pending !== ticket) return false
        pending = null
        return displayed
    }

    fun close() {
        closed = true
        pending = null
    }
}
