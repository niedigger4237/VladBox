package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import java.io.File

/**
 * «Запуск при загрузке»: скрипт в /data/adb/service.d (Magisk / KernelSU) запускает `asteriskd boot`
 * с отдельным подтверждённым загрузочным конфигом. Путь к нативным библиотекам приложения меняется при обновлении, поэтому
 * при включённой опции asteriskd, помощники и встроенное ядро копируются в [BIN].
 */
object RootBoot {
    private const val SCRIPT = "/data/adb/service.d/niefigger-hub.sh"
    private val BIN get() = "${RootCore.BASE}/bin"
    private val BOOT get() = "${RootCore.BASE}/boot"
    internal val bootConfigPath get() = "$BOOT/asteriskd.json"
    internal val bootCoreConfigPath get() = "$BOOT/config.json"
    internal val runtimeBootConfigPath get() = "$BOOT/runtime-asteriskd.json"
    internal val runtimeBootCorePath get() = "$BOOT/runtime-config.json"
    private val ready get() = "$BOOT/ready"
    private val monitorLock get() = "$BOOT/monitor.lock"
    private val libDir get() = SagerNet.application.applicationInfo.nativeLibraryDir

    internal fun adoptionEnabled(): Boolean =
        DataStore.configurationStore.getBoolean("startOnBoot", false) &&
            DataStore.serviceMode in listOf(
                io.nekohasekai.sagernet.Key.MODE_ROOT_TUN,
                io.nekohasekai.sagernet.Key.MODE_ROOT_TPROXY,
                io.nekohasekai.sagernet.Key.MODE_ROOT_TUN2SOCKS,
                io.nekohasekai.sagernet.Key.MODE_ROOT_BPF2SOCKS)

    private fun syncBootReceiver() {
        io.nekohasekai.sagernet.BootReceiver.enabled =
            DataStore.persistAcrossReboot || adoptionEnabled()
    }

    /** a file from the app's lib dir, or its persistent copy when start-on-boot is on */
    fun exec(f: File): File =
        if (DataStore.configurationStore.getBoolean("startOnBoot", false) && f.parent == libDir) File(BIN, f.name) else f

    /** Stop new autonomous transactions and wait for any in-flight one before
     * touching the daemon. The boot snapshot stays armed for the next reboot. */
    internal fun quiesceMonitor(): Boolean {
        if (!RootRuntimeLayout.ensure()) return false
        val result = RootShell.run(
            "set -e", "umask 077", RootRuntimeLayout.rootDirectoryCommand(BOOT),
            "test ! -L ${RootShell.q("$BOOT/manual-owner")} && test ! -L ${RootShell.q(monitorLock)}",
            "cat /proc/sys/kernel/random/boot_id > ${RootShell.q("$BOOT/manual-owner")}",
            "command -v flock >/dev/null 2>&1 || { echo 'ROOT handoff: flock unavailable' >&2; exit 1; }",
            "command -v timeout >/dev/null 2>&1 || { echo 'ROOT handoff: timeout unavailable' >&2; exit 1; }",
            "(timeout 90 flock -x 9) 9>${RootShell.q(monitorLock)}",
            timeoutMs = 95000,
        )
        if (!result.ok) Logs.w("ROOT monitor handoff failed: code=${result.code}, ${result.err.ifBlank { result.out }}")
        return result.ok
    }

    /** Serialize credential-file publication/removal across app processes and
     * with service.d. Do not unlink the monitor lock or manual-owner fence. */
    private fun snapshotTransaction(vararg commands: String, timeoutMs: Long = 60000): RootShell.Result =
        RootShell.run(
            "set -e", "umask 077", RootRuntimeLayout.rootDirectoryCommand(BOOT),
            "test ! -L ${RootShell.q(monitorLock)}",
            "(", "timeout 30 flock -x 9",
            *commands, ") 9>${RootShell.q(monitorLock)}", timeoutMs = timeoutMs
        )

    /** Called only after disabling boot or a confirmed stop. Keep binaries,
     * diagnostics, revision leases and recovery evidence for future sessions.
     * Failure is nonfatal: never delete a possibly live config. */
    @Synchronized
    internal fun purgeDisabledSnapshot() {
        if (DataStore.configurationStore.getBoolean("startOnBoot", false)) return
        runCatching {
            val evidence = RootDaemon.cleanupEvidence()
            if (!RootShutdownPolicy.mayPurgeDisabledSnapshot(
                    DataStore.configurationStore.getBoolean("startOnBoot", false), evidence)) return
            val names = listOf("asteriskd.json", "config.json", "runtime-asteriskd.json",
                "runtime-config.json", "tun-template.json", "daemon-template.json",
                "tether-policy", "downstream-status", "input-revision",
                "asteriskd.json.new", "config.json.new", "input-revision.new", "ready.new")
            val paths = names.joinToString(" ") { RootShell.q("$BOOT/$it") }
            val binary = RootShell.q(File(libDir, "libasteriskd.so"))
            val result = snapshotTransaction(
                "test ! -e ${RootShell.q(SCRIPT)} && test ! -e ${RootShell.q(ready)} || exit 0",
                "STATUS=\$(timeout 5 $binary status 2>&1) || [ \"\$?\" = 3 ] || exit 1",
                "printf '%s\\n' \"\$STATUS\" | grep -Eq '\"code\"[[:space:]]*:[[:space:]]*\"not_running\"' || exit 0",
                // A launcher may not yet have bound its control socket.
                "command -v pgrep >/dev/null 2>&1 || exit 1",
                "if pgrep -x libasteriskd.so >/dev/null; then exit 0; else test \"\$?\" = 1 || exit 1; fi",
                "rm -f $paths"
            )
            if (!result.ok) Logs.w("ROOT boot: disabled snapshot cleanup deferred")
        }.onFailure { Logs.w(it) }
    }

    /** copies the executables (called on every start while the option is on) */
    @Synchronized
    fun stage(enabled: Boolean = DataStore.configurationStore.getBoolean("startOnBoot", false)): String? {
        if (!enabled) return null
        val names = listOf("libasteriskd.so", "libhevtun.so", "libbpf2socks.so", "libbpf-matcher.so", "libsingbox.so")
        val cmds = mutableListOf("set -e", "umask 077",
            RootRuntimeLayout.rootDirectoryCommand(BIN), RootRuntimeLayout.rootDirectoryCommand(BOOT),
            "rm -f ${RootShell.q(ready)}")
        for (n in names) {
            val src = File(libDir, n)
            if (!src.isFile) continue
            val target = RootShell.q("$BIN/$n")
            val temp = RootShell.q("$BIN/.$n.new")
            // Never overwrite a running executable in place; preserve the old file if copying fails.
            cmds += "if ! cmp -s ${RootShell.q(src)} $target; then rm -f $temp; cp ${RootShell.q(src)} $temp; chmod 755 $temp; mv -f $temp $target; else chmod 755 $target; fi"
        }
        val result = snapshotTransaction(*cmds.toTypedArray(), timeoutMs = 90_000)
        if (!result.ok) return result.err.ifBlank { "Cannot stage ROOT executables" }
        return installMonitor()?.let { it } ?: installScript()
    }

    private fun script(): String = """#!/system/bin/sh
# NieFigger Hub: root service at boot (written by the app, do not edit)
umask 077
BASE=${RootShell.q(RootCore.BASE)}
until [ "${'$'}(getprop sys.boot_completed)" = "1" ]; do sleep 2; done
# Credential-encrypted runtime is available after the owning user unlocks.
while :; do
    USER_STATE="${'$'}(am get-started-user-state ${android.os.Process.myUid() / 100000} 2>/dev/null)"
    case "${'$'}USER_STATE" in
        RUNNING_UNLOCKED) break;;
        BOOTING|RUNNING_LOCKED|RUNNING_UNLOCKING) sleep 5;;
        *) exit 0;;
    esac
done
[ -d "${'$'}BASE" ] && [ ! -L "${'$'}BASE" ] &&
    [ "${'$'}(stat -c %u "${'$'}BASE")" = "${android.os.Process.myUid()}" ] || exit 0
[ -f "${'$'}BASE/boot/ready" ] && [ -f "${'$'}BASE/boot/asteriskd.json" ] && [ -f "${'$'}BASE/boot/config.json" ] || exit 0
[ -d "${'$'}BASE/logs" ] && [ ! -L "${'$'}BASE/logs" ] || exit 1
for DIR in "${'$'}BASE/boot" "${'$'}BASE/bin"; do
    [ -d "${'$'}DIR" ] && [ ! -L "${'$'}DIR" ] &&
        [ "${'$'}(stat -c '%u:%a' "${'$'}DIR")" = '0:700' ] || exit 1
done
[ ! -L "${'$'}BASE/boot/monitor.lock" ] || exit 1
# Serialize initial launch with interactive ownership handoff.
command -v flock >/dev/null 2>&1 || exit 1
command -v timeout >/dev/null 2>&1 || exit 1
(
timeout 30 flock -x 9 || exit 1
# A manual connection may already have started during boot.
BOOT_ID="${'$'}(cat /proc/sys/kernel/random/boot_id)" || exit 1
[ "${'$'}(cat "${'$'}BASE/boot/manual-owner" 2>/dev/null)" != "${'$'}BOOT_ID" ] || exit 0
STATUS="${'$'}(timeout 5 "${'$'}BASE/bin/libasteriskd.so" status 2>&1)"
printf '%s\n' "${'$'}STATUS" | grep -Eq '"code"[[:space:]]*:[[:space:]]*"not_running"' || exit 0
[ -f "${'$'}BASE/boot/ready" ] || exit 0
GEN="${'$'}(cat "${'$'}BASE/boot/ready")"
[ -n "${'$'}GEN" ] || exit 0
# Global offload settings can survive a reboot. Do not launch ROOT over
# unresolved ordinary VPN tether resources or an active recovery lease.
RECOVERY=${RootShell.q(RootRuntimeLayout.recovery.absolutePath)}
[ ! -L "${'$'}RECOVERY" ] || exit 0
if [ -e "${'$'}RECOVERY" ]; then
    [ -d "${'$'}RECOVERY" ] &&
        [ "${'$'}(stat -c %u "${'$'}RECOVERY")" = 0 ] &&
        [ ! -L "${'$'}RECOVERY/lock" ] || exit 0
    (flock -n -x 8 && [ ! -e "${'$'}RECOVERY/ipv4" ] &&
        [ ! -e "${'$'}RECOVERY/ipv6" ] && [ ! -e "${'$'}RECOVERY/guard" ]) 8>"${'$'}RECOVERY/lock" || exit 0
fi
# Reject stale or interrupted app-side configuration changes.
REV_DIR="${'$'}BASE/boot-inputs"
[ -d "${'$'}REV_DIR" ] && [ ! -L "${'$'}REV_DIR" ] || exit 0
[ -f "${'$'}REV_DIR/revision" ] && [ ! -L "${'$'}REV_DIR/revision" ] || exit 0
[ -f "${'$'}BASE/boot/input-revision" ] && [ ! -L "${'$'}BASE/boot/input-revision" ] || exit 0
for P in "${'$'}REV_DIR"/pending-*; do
    [ ! -e "${'$'}P" ] || exit 0
done
INPUT_REV="${'$'}(cat "${'$'}BASE/boot/input-revision")" || exit 0
[ -n "${'$'}INPUT_REV" ] && [ "${'$'}(cat "${'$'}REV_DIR/revision")" = "${'$'}INPUT_REV" ] || exit 0
nohup "${'$'}BASE/bin/libasteriskd.so" boot --config "${'$'}BASE/boot/asteriskd.json" </dev/null >"${'$'}BASE/logs/boot.out" 2>&1 9>&- &
# Keep the handoff lock until the native control socket has appeared.
for attempt in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
    STATUS="${'$'}(timeout 3 "${'$'}BASE/bin/libasteriskd.so" status 2>&1)"
    if printf '%s\n' "${'$'}STATUS" | grep -Eq '"owner"[[:space:]]*:[[:space:]]*"asteriskbox"'; then break; fi
    sleep 1
done
if [ -f "${'$'}BASE/boot/tether-policy" ]; then
    nohup sh "${'$'}BASE/bin/boot-tether-monitor.sh" "${'$'}BASE" "${'$'}GEN" </dev/null >/dev/null 2>&1 9>&- &
fi
) 9>"${'$'}BASE/boot/monitor.lock"
"""

    private fun installMonitor(): String? {
        val tmp = File.createTempFile("boot-monitor-", ".sh", SagerNet.application.noBackupFilesDir)
        return try {
            SagerNet.application.assets.open("root/boot-tether-monitor.sh").use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            val target = "$BIN/boot-tether-monitor.sh"
            val r = RootShell.run("set -e", "umask 077",
                "cp ${RootShell.q(tmp)} ${RootShell.q(target + ".new")}",
                "chmod 700 ${RootShell.q(target + ".new")}",
                "mv -f ${RootShell.q(target + ".new")} ${RootShell.q(target)}")
            if (r.ok) null else r.err.ifBlank { "Cannot install ROOT boot monitor" }
        } finally {
            tmp.delete()
        }
    }

    private fun installScript(): String? {
        val tmp = File.createTempFile("niefigger-boot-", ".sh", SagerNet.application.noBackupFilesDir)
        return try {
            tmp.writeText(script())
            val r = RootShell.run(
                "set -e", "umask 077", "mkdir -p /data/adb/service.d",
                "cp -f ${RootShell.q(tmp)} ${RootShell.q(SCRIPT + ".new")}",
                "chmod 755 ${RootShell.q(SCRIPT + ".new")}",
                "mv -f ${RootShell.q(SCRIPT + ".new")} ${RootShell.q(SCRIPT)}",
            )
            if (r.ok) null else r.err.ifBlank { "Cannot install ROOT boot script" }
        } finally {
            tmp.delete()
        }
    }

    /** Publish only after the interactive daemon has passed readiness. A missing
     * marker prevents the boot script from consuming an incomplete pair. */
    @Synchronized
    internal fun publish(coreJson: String, daemonJson: String, tetherPolicy: String? = null, tunTemplate: String? = null, daemonTemplate: String? = null, inputRevision: String? = null): String? {
        if (!DataStore.configurationStore.getBoolean("startOnBoot", false)) return null
        if (inputRevision == null || !RootBootInputs.matches(inputRevision))
            return "ROOT boot inputs changed; reconnect to arm the current configuration"
        // The gateway boot base must never retain last boot's names or
        // indices. Only the monitor can materialize an exact live template.
        val daemonDocument = runCatching { JsonParser.parseString(daemonJson).asJsonObject }.getOrNull()
            ?: return "Invalid ROOT boot daemon config"
        val gateway = daemonDocument.getAsJsonObject("network")?.has("nfHevGatewayDnsPort") == true
        if (gateway) {
            val valid = runCatching {
                val network = daemonDocument.getAsJsonObject("network")
                val port = network.get("nfHevGatewayDnsPort")
                val policy = tetherPolicy.orEmpty().lineSequence().toList()
                val expected = daemonDocument.deepCopy().apply {
                    addProperty("coreConfigPath", runtimeBootCorePath)
                    getAsJsonObject("network").add("hotspotInterfaces", JsonArray().apply {
                        add("__NF_BOOT_IFACES__")
                    })
                }
                daemonDocument.get("mode").asString == "tun2socks" &&
                    daemonDocument.get("coreType").asString == "sing-box" &&
                    daemonDocument.get("coreConfigPath").asString == bootCoreConfigPath &&
                    port.isJsonPrimitive && port.asJsonPrimitive.isNumber &&
                    (port.asString.toIntOrNull() ?: 0) in 1024..65535 &&
                    network.get("nfTetherDnsHijack").asBoolean &&
                    network.getAsJsonArray("hotspotInterfaces").size() == 0 &&
                    daemonDocument.getAsJsonObject("serviceControl").get("enabled").asBoolean == false &&
                    policy.filter { it.startsWith("mode ") } == listOf("mode tun2socks") &&
                    policy.none { it.substringBefore(' ') == "gateway" } &&
                    tunTemplate == null && daemonTemplate != null &&
                    JsonParser.parseString(daemonTemplate).asJsonObject == expected
            }.getOrDefault(false)
            if (!valid) return "Gateway DNS boot requires an empty HEV base, exact downstream template and disabled Service Control"
        }
        val core = File.createTempFile("boot-core-", ".json", SagerNet.application.noBackupFilesDir)
        val daemon = File.createTempFile("boot-daemon-", ".json", SagerNet.application.noBackupFilesDir)
        val policy = File.createTempFile("boot-tether-", ".txt", SagerNet.application.noBackupFilesDir)
        val tun = File.createTempFile("boot-tun-", ".json", SagerNet.application.noBackupFilesDir)
        val daemonTun = File.createTempFile("boot-tun-daemon-", ".json", SagerNet.application.noBackupFilesDir)
        return try {
            core.writeText(coreJson)
            daemon.writeText(daemonJson)
            policy.writeText(if (gateway) tetherPolicy.orEmpty().trimEnd() + "\ngateway 1\n" else tetherPolicy.orEmpty())
            tun.writeText(tunTemplate.orEmpty())
            daemonTun.writeText(daemonTemplate.orEmpty())
            val policyPath = "$BOOT/tether-policy"
            val generation = java.util.UUID.randomUUID().toString()
            val result = snapshotTransaction(
                "test -f ${RootShell.q(SCRIPT)}",
                "rm -f ${RootShell.q(ready)}",
                "cp ${RootShell.q(core)} ${RootShell.q(bootCoreConfigPath + ".new")}",
                "cp ${RootShell.q(daemon)} ${RootShell.q(bootConfigPath + ".new")}",
                "chmod 600 ${RootShell.q(bootCoreConfigPath + ".new")} ${RootShell.q(bootConfigPath + ".new")}",
                "mv -f ${RootShell.q(bootCoreConfigPath + ".new")} ${RootShell.q(bootCoreConfigPath)}",
                "mv -f ${RootShell.q(bootConfigPath + ".new")} ${RootShell.q(bootConfigPath)}",
                "rm -f ${RootShell.q("$BOOT/downstream-status")} ${RootShell.q(policyPath)} ${RootShell.q("$BOOT/tun-template.json")} ${RootShell.q("$BOOT/daemon-template.json")}",
                if (gateway) "cp ${RootShell.q(daemonTun)} ${RootShell.q("$BOOT/daemon-template.json")} && chmod 600 ${RootShell.q("$BOOT/daemon-template.json")}" else if (tunTemplate != null && daemonTemplate != null) "cp ${RootShell.q(tun)} ${RootShell.q("$BOOT/tun-template.json")} && cp ${RootShell.q(daemonTun)} ${RootShell.q("$BOOT/daemon-template.json")} && chmod 600 ${RootShell.q("$BOOT/tun-template.json")} ${RootShell.q("$BOOT/daemon-template.json")}" else "true",
                if (tetherPolicy != null) "cp ${RootShell.q(policy)} ${RootShell.q(policyPath)} && chmod 600 ${RootShell.q(policyPath)}" else "true",
                "printf '%s\\n' ${RootShell.q(inputRevision)} > ${RootShell.q("$BOOT/input-revision.new")}",
                "mv -f ${RootShell.q("$BOOT/input-revision.new")} ${RootShell.q("$BOOT/input-revision")}",
                "printf '%s\\n' ${RootShell.q(generation)} > ${RootShell.q(ready + ".new")}",
                "mv -f ${RootShell.q(ready + ".new")} ${RootShell.q(ready)}",
            )
            if (!result.ok) result.err.ifBlank { "Cannot publish ROOT boot config" }
            else if (!RootBootInputs.matches(inputRevision)) "ROOT boot inputs changed during publication; reconnect"
            else {
                Logs.i("ROOT boot: snapshot ready")
                null
            }
        } finally {
            core.delete()
            daemon.delete()
            policy.delete()
            tun.delete()
            daemonTun.delete()
        }
    }

    /** Commit the preference only after the requested root operation succeeds. */
    @Synchronized
    fun apply(enable: Boolean): String? {
        if (!RootShell.isAvailable()) return "root is not available"
        if (enable) {
            RootDaemon.preparePrivateRuntime()?.let { return it }
            if (RootBootInputs.capture() == null) return "ROOT boot inputs are busy; try again"
        }
        if (!quiesceMonitor()) return "Cannot stop autonomous ROOT monitor transaction"
        return runCatching {
            RootBootInputs.change {
                if (!enable) {
                    val result = snapshotTransaction("rm -f ${RootShell.q(ready)} ${RootShell.q(SCRIPT)} ${RootShell.q(SCRIPT + ".new")}")
                    if (!result.ok) result.err.ifBlank { "Cannot remove boot script" }
                    else {
                        DataStore.configurationStore.putBoolean("startOnBoot", false)
                        syncBootReceiver()
                        purgeDisabledSnapshot()
                        null
                    }
                } else {
                    val error = stage(enabled = true)
                    if (error == null) {
                        DataStore.configurationStore.putBoolean("startOnBoot", true)
                        syncBootReceiver()
                        Logs.i("ROOT boot: waiting for a verified connection")
                    }
                    error
                }
            }
        }.getOrElse { it.message ?: "Cannot change ROOT boot configuration" }
    }
}
