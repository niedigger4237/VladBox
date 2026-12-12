package com.niefigger.hub.fmt

import com.niefigger.hub.SingBoxOptions.*
import com.niefigger.hub.bg.root.RootDaemon

/** Shared service listeners. Android supplies the live interface/UID policy and TUN addresses. */
internal fun managedInbounds(
    plan: ManagedInboundPolicy.Plan, bind: String,
    configureRoot: Inbound_TunOptions.() -> Unit,
    configureTun: Inbound_TunOptions.() -> Unit,
): MutableList<Inbound> {
    val listeners = mutableListOf<Inbound>()
    if (plan.test) return listeners
    if (plan.tproxy) listeners.add(Inbound_TProxyOptions().apply {
        type = "tproxy"
        tag = "tproxy-in"
        listen = "::"
        listen_port = plan.tproxyPort
    })
    if (plan.vpn || plan.rootTun) listeners.add(Inbound_TunOptions().apply {
        type = "tun"
        tag = "tun-in"
        if (plan.rootTun) {
            interface_name = RootDaemon.TUN_DEVICE
            auto_route = true
            strict_route = false
            auto_redirect = true
            configureRoot()
        }
        configureTun()
    })
    listeners.add(Inbound_MixedOptions().apply {
        type = "mixed"
        tag = TAG_MIXED
        listen = bind
        listen_port = plan.mixedPort
    })
    if (plan.socksHelper) listeners.add(Inbound_SocksOptions().apply {
        type = "socks"
        tag = TAG_SOCKS_HELPER
        listen = LOCALHOST
        listen_port = plan.socksPort
    })
    return listeners
}
