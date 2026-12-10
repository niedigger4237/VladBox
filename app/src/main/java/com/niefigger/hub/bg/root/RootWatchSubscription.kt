package com.niefigger.hub.bg.root

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Consume a single watch subscription within the caller's existing observer job. */
internal suspend fun consumeRootWatchSubscription(
    binary: File, pid: Int, mode: String, serviceControlArmed: Boolean,
    confirmation: RootHealthConfirmation, publish: suspend (RootHealth) -> Unit,
): Boolean {
    var received = false
    coroutineScope {
        val events = RootWatch.events(binary, pid, mode).produceIn(this)
        try {
            while (true) {
                val next = withTimeoutOrNull(if (received) RootWatchRetryPolicy.QUIET_TIMEOUT_MS else RootWatchRetryPolicy.INITIAL_TIMEOUT_MS) {
                    events.receiveCatching().getOrNull()
                } ?: break
                // Watch is a hint for terminal states. Only separate
                // status observations can confirm a crash.
                val health = next.forObserver(serviceControlArmed)
                if (health == RootHealth.ABSENT || health == RootHealth.FAILED) break
                received = true
                confirmation.reset()
                publish(health)
            }
        } finally {
            events.cancel()
        }
    }
    return received
}
