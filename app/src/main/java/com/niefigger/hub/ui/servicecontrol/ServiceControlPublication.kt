package com.niefigger.hub.ui.servicecontrol

/** Main-thread ownership of a visible screen's binding and connected snapshot request. */
internal class ServiceControlPublication {
    class Binding internal constructor()
    class Request internal constructor()

    private var binding: Binding? = null
    private var request: Request? = null

    fun attach(): Binding? {
        if (binding != null) return null
        return Binding().also { binding = it }
    }

    fun connected(owner: Binding): Request? {
        if (binding !== owner) return null
        return Request().also { request = it }
    }

    fun acceptsLive(owner: Binding): Boolean = binding === owner && request != null

    fun acceptsSnapshot(owner: Binding, ticket: Request): Boolean =
        binding === owner && request === ticket

    fun disconnected(owner: Binding): Boolean {
        if (binding !== owner) return false
        request = null
        return true
    }

    fun detach() {
        binding = null
        request = null
    }
}
