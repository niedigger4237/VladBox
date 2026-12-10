package com.niefigger.hub.ui.reorder

/** Rotate existing order slots; the adapter owns its list and pending stable-ID map. */
internal object DragOrderPolicy {
    fun <T> move(
        from: Int, to: Int,
        itemAt: (Int) -> T,
        placeAt: (Int, T) -> Unit,
        readOrder: (T) -> Long,
        writeOrder: (T, Long) -> Unit,
        markUpdated: (T) -> Unit,
    ) {
        val first = itemAt(from)
        var previousOrder = readOrder(first)
        val (step, range) = if (from < to) Pair(1, from until to) else Pair(
            -1, from downTo to + 1
        )
        for (i in range) {
            val next = itemAt(i + step)
            val order = readOrder(next)
            writeOrder(next, previousOrder)
            previousOrder = order
            placeAt(i, next)
            markUpdated(next)
        }
        writeOrder(first, previousOrder)
        placeAt(to, first)
        markUpdated(first)
    }
}
