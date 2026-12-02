package io.nekohasekai.sagernet.bg.root

/**
 * Owner serializes update/close and tick admission on the monitor lock.
 * A cancelled scheduled task may still run: the captured epoch must be
 * checked under that same lock before submitting any reconciliation.
 */
internal class RootTetherWatchdog(
    private val schedule: (Long) -> (() -> Unit),
) {
    private var epoch: Long? = null
    private var cancel: (() -> Unit)? = null
    private var closed = false

    fun update(runningEpoch: Long?) {
        if (closed || epoch == runningEpoch) return
        cancel?.invoke()
        cancel = null
        epoch = null
        if (runningEpoch != null) {
            cancel = schedule(runningEpoch)
            epoch = runningEpoch
        }
    }

    fun accepts(tickEpoch: Long): Boolean = !closed && epoch == tickEpoch

    fun close() {
        update(null)
        closed = true
    }

    companion object {
        const val INTERVAL_SECONDS = 15L
    }
}
