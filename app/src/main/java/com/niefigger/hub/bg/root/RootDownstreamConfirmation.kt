package com.niefigger.hub.bg.root

/** Worker-owned stable downstream confirmation; no scheduling, ROOT I/O or lifecycle mutation. */
internal class RootDownstreamConfirmation<T : Any>(private val confirmMs: Long) {
    private var candidate: T? = null
    private var candidateSince = 0L
    private var candidateEpoch = -1L

    fun enterEpoch(epoch: Long) {
        if (candidateEpoch != epoch) {
            reset()
            candidateEpoch = epoch
        }
    }

    fun reset() {
        candidate = null
    }

    /** Positive delay until another observation; null means confirmed. */
    fun remaining(observed: T, requiresRestart: (T, T) -> Boolean, now: () -> Long): Long? {
        if (candidate?.let { requiresRestart(it, observed) } != false) {
            // A transient interface/address change must not cause a restart.
            candidate = observed
            candidateSince = now()
            return confirmMs
        }
        val remaining = confirmMs - (now() - candidateSince)
        if (remaining > 0) return remaining
        reset()
        return null
    }
}
