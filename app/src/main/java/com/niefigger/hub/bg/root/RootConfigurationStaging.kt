package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.bg.root.RootDaemon.DownstreamSnapshot
import com.niefigger.hub.bg.root.RootDaemon.Mode
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.logging.Logs
import java.io.File

/** Stage and validate the live configuration only after prior-supervisor cleanup. */
internal fun RootDaemon.stageRootConfiguration(
    mode: Mode, core: RootCore.Active, managed: Boolean, ipv6: Boolean,
    stagedCorePath: String, tproxyPort: Int, effectiveConfig: String, baseConfig: String,
    flowToken: String?, useMatcher: Boolean, daemonDownstreams: List<String>?,
    dynamicDownstreams: DownstreamSnapshot?, serviceControl: JsonObject, gatewayDnsPort: Int?,
    withLogFile: (String) -> String, mark: (String) -> Unit,
): String? {
    val stage = File(NieFiggerHub.application.noBackupFilesDir, "root-stage").apply { mkdirs() }
    try {
        val cfg = File(stage, "config.json").apply { writeText(withLogFile(effectiveConfig)) }
        val dnsCaptureRequested = false // Ignore previously saved experimental settings.
        val tetherDnsHijack = gatewayDnsPort != null || RootTetherDnsPolicy.enabled(
            requested = dnsCaptureRequested,
            managed = managed && core.bundled,
            supportedMode = mode == Mode.TPROXY || mode == Mode.TUN2SOCKS,
            exactDownstreams = daemonDownstreams != null,
            startOnBoot = DataStore.configurationStore.getBoolean("startOnBoot", false),
            coreConfig = baseConfig
        )
        if (dnsCaptureRequested)
            Logs.i("ROOT ${mode.wire} tether DNS interception: ${if (gatewayDnsPort != null) "experimental gateway DNS" else if (!tetherDnsHijack) "not eligible" else if (mode == Mode.TUN2SOCKS) if (ipv6) "IPv4 and IPv6 non-local DNS only" else "IPv4 non-local unicast only" else "enabled"}")
        val dcfg = File(stage, "asteriskd.json").apply {
            writeText(buildConfig(mode, stagedCorePath, tproxyPort, ipv6, effectiveConfig, flowToken, useMatcher, daemonDownstreams,
                dynamicDownstreams?.ipv6Prefixes.orEmpty().map { it.subnet }, serviceControl, tetherDnsHijack, gatewayDnsPort))
        }
        if (managed) {
            com.niefigger.hub.fmt.ManagedInboundPolicy.validateRootDelivery(
                com.google.gson.JsonParser.parseString(cfg.readText()).asJsonObject,
                com.google.gson.JsonParser.parseString(dcfg.readText()).asJsonObject, mode.wire)
        }
        mark("generate configs")
        val prep = RootShell.run(
            "set -e",
            "umask 077",
            // All modes use the same root-owned directory, including the gateway WAL.
            RootRuntimeLayout.rootDirectoryCommand(runDir),
            "test -d ${RootShell.q(logDir)} && test ! -L ${RootShell.q(logDir)} && test \"\$(stat -c %u ${RootShell.q(logDir)})\" = ${android.os.Process.myUid()}",
            "rm -f ${RootShell.q(runDir)}/geoip.db ${RootShell.q(runDir)}/geosite.db",
            "rm -f ${RootShell.q(runDir)}/nf-tether-request ${RootShell.q(runDir)}/nf-tether-request.new ${RootShell.q(runDir)}/nf-tether-ack ${RootShell.q(runDir)}/.nf-tether-ack.new",
            "cp -f ${RootShell.q(cfg)} ${RootShell.q("$configPath.new")} && chmod 600 ${RootShell.q("$configPath.new")} && mv -f ${RootShell.q("$configPath.new")} ${RootShell.q(configPath)} || exit 1",
            "cp -f ${RootShell.q(dcfg)} ${RootShell.q("$daemonConfigPath.new")} && chmod 600 ${RootShell.q("$daemonConfigPath.new")} && mv -f ${RootShell.q("$daemonConfigPath.new")} ${RootShell.q(daemonConfigPath)} || exit 1",
            "test -x ${RootShell.q(binary)}",
            when (mode) {
                Mode.TUN2SOCKS -> "test -x ${RootShell.q(hevBinary)}"
                Mode.BPF2SOCKS -> "test -x ${RootShell.q(bpfBinary)}"
                else -> "true"
            },
            // Validate the installed JSON with the exact staged executable, before launching.
            // Keep both operations in one su transaction, preserving the failure reason.
            "${RootShell.q(stagedCorePath)} check -c ${RootShell.q(configPath)} || { echo 'sing-box check failed' >&2; exit 1; }",
            timeoutMs = 40_000,
        )
        if (!prep.ok) return prep.err.ifBlank { prep.out }.ifBlank { "cannot prepare or validate $runDir" }
    } finally {
        stage.deleteRecursively()
    }
    return null
}
