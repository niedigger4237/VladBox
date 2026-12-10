package com.niefigger.hub.ui.profile

/** Activity-owned listener lifetime. View callbacks run on Main, preference callbacks may not. */
internal class ProfileEditorDirtyState {
    private var resetOnFirstView = false
    @Volatile private var observing = false

    fun prepare(restored: Boolean) {
        resetOnFirstView = !restored
    }

    fun viewReady(ownsCache: Boolean, resetDirty: () -> Unit, register: () -> Unit) {
        if (!ownsCache || observing) return
        if (resetOnFirstView) {
            resetDirty()
            resetOnFirstView = false
        }
        observing = true
        register()
    }

    fun shouldMarkDirty(isDirtyKey: Boolean, ownsCache: () -> Boolean): Boolean =
        observing && !isDirtyKey && ownsCache()

    fun destroy(unregister: () -> Unit) {
        if (!observing) return
        observing = false
        unregister()
    }
}
