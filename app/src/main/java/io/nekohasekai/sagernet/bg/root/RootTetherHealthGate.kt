package io.nekohasekai.sagernet.bg.root

/** A delayed downstream confirmation belongs to one observed running epoch.
 * No ROOT I/O or lifecycle mutation is performed here. */
internal class RootTetherHealthGate(initial: RootHealth) {
    private data class Snapshot(val health: RootHealth, val epoch: Long)
    @Volatile private var snapshot = Snapshot(initial, 0L)

    @Synchronized
    fun update(health: RootHealth): Boolean {
        val old = snapshot
        if (old.health == health) return false
        snapshot = Snapshot(health, old.epoch + 1L)
        return true
    }

    fun runningEpoch(): Long? = snapshot.let {
        if (it.health == RootHealth.RUNNING) it.epoch else null
    }

    fun permits(epoch: Long): Boolean = runningEpoch() == epoch
}
