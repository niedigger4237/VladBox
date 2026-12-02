package io.nekohasekai.sagernet.database

/** A compensating transaction across independent stores. Call under the
 * route dependency fence. The journaled variant provides crash recovery for route selection. */
internal object RouteSwitchTransaction {
    /** The durable undo record is the commit boundary: its presence means
     * recover previous, even when the new selected snapshot was published. */
    fun <T> applyJournaled(previous: T, next: T, prepare: (T) -> Unit,
                           writeActive: (T) -> Unit, publish: (T) -> Unit, clear: () -> Unit) {
        prepare(previous)
        try {
            writeActive(next)
            publish(next)
        } catch (failure: Exception) {
            try {
                recover(previous, writeActive, publish, clear)
            } catch (rollback: Exception) {
                if (rollback !== failure) failure.addSuppressed(rollback)
            }
            throw failure
        }
        // Do not attempt a second rollback if removal/fsync fails: the
        // journal may already be absent. Both stores hold the new state.
        clear()
    }

    fun <T> recover(previous: T, writeActive: (T) -> Unit, publish: (T) -> Unit, clear: () -> Unit) {
        writeActive(previous)
        publish(previous)
        clear()
    }

    fun <T> apply(previous: T, next: T, writeActive: (T) -> Unit, publish: (T) -> Unit) {
        try {
            writeActive(next)
            publish(next)
        } catch (failure: Exception) {
            // Try both compensations even if one of them fails.
            try { writeActive(previous) } catch (rollback: Exception) {
                if (rollback !== failure) failure.addSuppressed(rollback)
            }
            try { publish(previous) } catch (rollback: Exception) {
                if (rollback !== failure) failure.addSuppressed(rollback)
            }
            throw failure
        }
    }
}
