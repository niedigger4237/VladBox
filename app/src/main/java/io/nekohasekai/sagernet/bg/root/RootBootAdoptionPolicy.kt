package io.nekohasekai.sagernet.bg.root

/** Only verified stable native states can be adopted. A paused policy
 * supervisor is owned even when no core process is currently running. */
internal object RootBootAdoptionPolicy {
    fun waiting(health: RootHealth, armed: Boolean): Boolean? = when (health) {
        RootHealth.RUNNING -> false
        RootHealth.INACTIVE, RootHealth.CYCLE_FAILED -> if (armed) true else null
        else -> null
    }

    /** Manual Stop always wins, even if Reload already obtained a verified state.
     * A missing or uncertain native state never authorizes a fresh start. */
    fun restartWaiting(restartRequested: Boolean, cleaned: Boolean, verifiedWaiting: Boolean?): Boolean? =
        if (restartRequested && cleaned) verifiedWaiting else null
}
