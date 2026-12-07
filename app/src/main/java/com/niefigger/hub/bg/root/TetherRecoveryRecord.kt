package com.niefigger.hub.bg.root

/** Canonical recovery record encoding; the shell executor remains the validator. */
internal object TetherRecoveryRecord {
    fun route(family: Int, boot: String, suffix: String, table: Int, pref: Int,
              up: String, down: List<Pair<String, String>>): String = buildString {
        appendLine("route $family $boot $suffix $table $pref $up")
        down.distinct().sortedWith(compareBy({ it.first }, { it.second })).forEach {
            appendLine("down ${it.first} ${it.second}")
        }
    }

    fun guard(tag: String, before: String, names: Collection<String>): String = buildString {
        appendLine("guard $tag $before")
        names.distinct().sorted().forEach { appendLine("iface $it") }
    }
}
