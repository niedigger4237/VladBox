package com.niefigger.hub.ui.importing

/** Main-thread permission for a confirmed import to publish a single UI result. */
internal class MainImportResultPublication {
    class Ticket internal constructor()

    private var current: Ticket? = null

    fun begin(): Ticket = Ticket().also { current = it }

    fun consume(ticket: Ticket): Boolean {
        if (current !== ticket) return false
        current = null
        return true
    }

    fun invalidate() {
        current = null
    }
}
