package com.niefigger.hub.ui.connection

/** Main-thread identity of a binding and its latest asynchronous state snapshot. */
internal class MainServicePublication {
    class Request internal constructor()

    private var binding: Any? = null
    private var request: Request? = null

    fun attach(source: Any) {
        binding = source
        request = null
    }

    fun owns(source: Any): Boolean = binding === source

    fun begin(source: Any): Request? {
        if (!owns(source)) return null
        return Request().also { request = it }
    }

    fun accepts(source: Any, ticket: Request): Boolean =
        owns(source) && request === ticket

    fun disconnected(source: Any) {
        if (owns(source)) request = null
    }

    fun close() {
        binding = null
        request = null
    }
}
