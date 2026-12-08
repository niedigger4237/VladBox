package com.niefigger.hub.ui.profile

import java.util.concurrent.atomic.AtomicBoolean

/** One admitted save per editor instance; a failed attempt may be retried. */
internal class ProfileEditorSaveGate {
    private val claimed = AtomicBoolean(false)

    suspend fun run(save: suspend () -> Unit) {
        if (!claimed.compareAndSet(false, true)) return
        try {
            save()
        } catch (failure: Throwable) {
            claimed.set(false)
            throw failure
        }
    }
}
