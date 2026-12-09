package com.niefigger.hub.ui.servicecontrol

/** Main-thread compare-before-write for a field dialog; not a storage transaction. */
internal object ServiceControlFieldEdit {
    fun commit(
        baseline: String, draft: String, allowed: () -> Boolean,
        read: () -> String, write: (String) -> Unit,
    ): Boolean {
        if (!allowed() || read() != baseline) return false
        write(draft.trim())
        return true
    }
}
