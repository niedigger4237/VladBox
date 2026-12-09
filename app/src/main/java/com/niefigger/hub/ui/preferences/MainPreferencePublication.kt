package com.niefigger.hub.ui.preferences

/** Main-thread preference UI admission. Reload is always explicitly confirmed. */
internal class MainPreferencePublication {
    class Ticket internal constructor()
    private var resumed = false
    private var closed = false
    private var pending = false
    private var current: Ticket? = null
    private var boundMode: String? = null

    fun noteBinding(mode: String) { boundMode = mode }

    fun needsBinding(mode: String): Boolean = !closed && boundMode != mode

    fun resume() { if (!closed) resumed = true }

    fun pause() {
        resumed = false
        current = null
    }

    fun close() {
        pause()
        clearReload()
        closed = true
    }

    fun requestReload() {
        if (!closed) {
            pending = true
            current = null
        }
    }

    fun takeReload(): Ticket? {
        if (closed || !resumed || !pending) return null
        pending = false
        return Ticket().also { current = it }
    }

    fun consumeReload(ticket: Ticket): Boolean {
        if (closed || !resumed || current !== ticket) return false
        current = null
        return true
    }

    fun clearReload() {
        pending = false
        current = null
    }
}
