package com.niefigger.hub.bg.root

/** Native launch transport; the caller retains readiness, ownership and failure cleanup. */
internal fun RootDaemon.launchRootSupervisor(monitorOnly: Boolean, serviceHandoff: String?): RootShell.Result {
    val command = if (monitorOnly) "monitor" else "start"
    val environment = RootShutdownHandoff.launchEnvironment(serviceHandoff)
    return RootShell.run(
        "${environment}nohup ${RootShell.q(binary)} $command --config ${RootShell.q(daemonConfigPath)} </dev/null >${RootShell.q("$logDir/asteriskd.out")} 2>&1 &",
        timeoutMs = 10_000,
    )
}
