package io.nekohasekai.sagernet.database

/** Reorder by stable IDs only. Reject stale list snapshots; do not overwrite
 * rule contents or reuse duplicate legacy priority values. */
internal object RuleOrderPolicy {
    data class Entry(val id: Long, val order: Long)

    fun plan(expected: List<Entry>, current: List<Entry>, desired: List<Long>): List<Entry> {
        check(current == expected) { "Routing rules changed. Reopen rules." }
        val ids = current.map { it.id }
        require(ids.all { it > 0 } && ids.distinct().size == ids.size &&
            desired.size == ids.size && desired.toSet() == ids.toSet() &&
            desired.distinct().size == desired.size) { "Invalid routing rule order" }
        if (desired == ids) return emptyList()
        val old = current.associateBy { it.id }
        return desired.mapIndexed { index, id -> Entry(id, index + 1L) }
            .filter { old[it.id]?.order != it.order }
    }
}
