package com.niefigger.hub.ui.importing

/** In-process main-thread inbox. Requests contain credentials and are never saved to a Bundle. */
internal class MainImportInbox {
    enum class Kind { SUBSCRIPTION, PROFILE }
    class Request(val uri: String, val kind: Kind)

    private val pending = ArrayDeque<Request>()
    private var owner: Any? = null
    var initialHandled = false
        private set

    fun admitInitial(restoredHandled: Boolean): Boolean {
        if (initialHandled) return false
        initialHandled = true
        return !restoredHandled
    }

    fun offer(uri: String, kind: Kind) {
        pending.addLast(Request(uri, kind))
    }

    fun claim(screen: Any): Request? {
        if (owner != null) return null
        return pending.firstOrNull()?.also { owner = screen }
    }

    fun owns(screen: Any, request: Request): Boolean =
        owner === screen && pending.firstOrNull() === request

    fun complete(screen: Any, request: Request): Boolean {
        if (!owns(screen, request)) return false
        pending.removeFirst()
        owner = null
        return true
    }

    fun release(screen: Any) {
        if (owner === screen) owner = null
    }
}
