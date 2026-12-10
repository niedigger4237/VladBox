package com.niefigger.hub.ui.profile

/** Screen access to the owning editor's observable preference cache. */
internal class WireGuardEditorBindings(
    private val ownsCache: () -> Boolean,
    private val canEdit: () -> Boolean,
    private val readText: (String) -> String,
    private val readFlag: (String) -> Boolean,
    private val writeText: (String, String) -> Unit,
    private val writeFlag: (String, Boolean) -> Unit,
) {
    fun read(key: String): String = if (ownsCache()) readText(key) else ""
    fun checked(key: String): Boolean = ownsCache() && readFlag(key)

    fun write(key: String, value: String) {
        if (ownsCache() && canEdit()) writeText(key, value)
    }

    fun toggle(key: String, value: Boolean) {
        if (ownsCache() && canEdit()) writeFlag(key, value)
    }
}
