package com.niefigger.hub.bg.root

import com.niefigger.hub.bg.root.RootDaemon.DownstreamSnapshot
import com.niefigger.hub.util.logging.Logs

/** App-owned tether rules. Caller retains the original session monitor and ownership checks. */
internal fun reconcileRootTetherRules(applied: DownstreamSnapshot, observed: DownstreamSnapshot?, repairForward: Boolean) {
    if (applied.blockIpv6) {
        val names = (applied.names + observed?.names.orEmpty()).distinct()
        if (!RootTetherIpv6Guard.ensure(names)) Logs.w("ROOT tether IPv6 guard: reconciliation failed")
    }
    if (repairForward && !RootTunForwarding.ensure(applied.names, applied.ipv6Enabled))
        Logs.w("ROOT TUN forwarding: reconciliation pending")
}

internal fun clearRootTetherRules(): Boolean {
    // Both families/guards must be attempted even when one fails.
    val forwarding = RootTunForwarding.clear()
    val ipv6 = RootTetherIpv6Guard.clear()
    return forwarding && ipv6
}
