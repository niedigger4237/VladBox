package io.nekohasekai.sagernet.bg.root

/** Unknown observations (a missing capability/link snapshot or a racing
 * default-network read) must not replace a verified identity. */
internal sealed class RootUnderlayState {
    object Absent : RootUnderlayState()
    data class Present(val handle: Long, val interfaceName: String) : RootUnderlayState()
}

internal class RootUnderlayIdentity {
    data class Change(val previous: RootUnderlayState?, val current: RootUnderlayState) {
        // Initial baseline and loss are not restart requests. A verified return
        // or changed physical identity is only a native rescan hint.
        val requestsRescan: Boolean get() = previous != null && current is RootUnderlayState.Present
    }

    private var last: RootUnderlayState? = null

    fun observe(current: RootUnderlayState?): Change? {
        if (current == null || current == last) return null
        return Change(last, current).also { last = current }
    }
}
