package com.niefigger.hub.ui.reorder

/**
 * One worker per adapter. Stage immutable order edits, publish only at drag commit,
 * and never hold the monitor during database writes.
 */
internal class DragCommitQueue<T> {
    private val staged = LinkedHashMap<Long, T>()
    private val queued = LinkedHashMap<Long, T>()
    private var running = false

    @Synchronized
    fun stage(id: Long, edit: T) {
        staged[id] = edit
    }

    /** True grants the caller ownership of the sole drain worker. */
    @Synchronized
    fun submit(): Boolean {
        queued.putAll(staged)
        staged.clear()
        if (running || queued.isEmpty()) return false
        running = true
        return true
    }

    @Synchronized
    private fun take(): Map<Long, T>? {
        if (queued.isEmpty()) {
            running = false
            return null
        }
        return LinkedHashMap(queued).also { queued.clear() }
    }

    /** Only the caller that acquired submit ownership may drain. */
    fun drain(write: (List<T>) -> Unit) {
        while (true) {
            val batch = take() ?: return
            try {
                write(batch.values.toList())
            } catch (failure: Throwable) {
                synchronized(this) {
                    // Retry the whole failed batch on the next submit; newer
                    // committed edits for the same ID always take precedence.
                    val newer = LinkedHashMap(queued)
                    queued.clear()
                    queued.putAll(batch)
                    queued.putAll(newer)
                    running = false
                }
                throw failure
            }
        }
    }
}
