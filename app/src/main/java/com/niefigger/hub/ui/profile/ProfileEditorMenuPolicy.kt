package com.niefigger.hub.ui.profile

/** Keep preference and database reads lazy; unavailable actions must not query storage. */
internal object ProfileEditorMenuPolicy {
    fun canMove(
        editingId: () -> Long,
        isBasicEditingGroup: () -> Boolean,
        basicGroupCount: () -> Int,
    ): Boolean = editingId() != 0L && isBasicEditingGroup() && basicGroupCount() > 1
}
