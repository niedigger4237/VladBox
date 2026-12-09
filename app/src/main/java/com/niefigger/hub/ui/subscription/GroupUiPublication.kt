package com.niefigger.hub.ui.subscription

/** Main-thread visibility epochs for subscription UI delivery. */
internal class GroupUiPublication {
    class Epoch internal constructor()
    private var current: Epoch? = null

    fun resume() { current = Epoch() }

    fun pause() { current = null }

    fun capture(): Epoch? = current

    fun accepts(epoch: Epoch): Boolean = current === epoch
}
