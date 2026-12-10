package com.niefigger.hub.ui.assets

/** Latest requested list wins; destroyed screens never publish a result. */
internal class AssetListPublication {
    private var generation = 0L
    private var closed = false

    fun begin(): Long = ++generation

    fun canPublish(id: Long): Boolean = !closed && id == generation

    fun close() {
        closed = true
    }
}
