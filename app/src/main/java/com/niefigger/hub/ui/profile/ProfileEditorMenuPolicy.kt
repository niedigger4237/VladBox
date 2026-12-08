package com.niefigger.hub.ui.profile

/** Keep preference and database reads lazy; unavailable actions must not query storage. */
internal object ProfileEditorMenuPolicy {
    fun canMove(
        editingId: () -> Long,
        isBasicEditingGroup: () -> Boolean,
        basicGroupCount: () -> Int,
    ): Boolean = editingId() != 0L && isBasicEditingGroup() && basicGroupCount() > 1

    fun canCreateShortcut(sdk: Int, editingId: () -> Long): Boolean =
        sdk >= 26 && editingId() != 0L
}
