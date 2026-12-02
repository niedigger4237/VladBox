package io.nekohasekai.sagernet.database

/** A compensating transaction across independent stores. Call under the
 * route dependency fence. A process death still needs a durable journal. */
internal object RouteSwitchTransaction {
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
