package com.niefigger.hub.bg.root

/** Pure interface validation, shared by ROOT configuration and host regression tests. */
internal object RootInterfacePolicy {
    val exactInterface = Regex("[A-Za-z0-9_.-]{1,15}")
    val interfaceSelector = Regex("[A-Za-z0-9_.-]{1,15}\\+?")

    fun interfaceItems(value: String) =
        value.split(Regex("[,;\\s]+")).filter { it.isNotBlank() }.distinct()

    fun validTunInterfaces(value: String, internalInterfaces: Set<String>): Boolean = interfaceItems(value).let { items ->
        items.size <= 16 && items.all { exactInterface.matches(it) && it !in internalInterfaces }
    }

    fun validIgnoredInterfaces(value: String, internalInterfaces: Set<String>): Boolean = interfaceItems(value).let { items ->
        items.size <= 16 && items.all { interfaceSelector.matches(it) && it.removeSuffix("+") !in internalInterfaces }
    }
}
