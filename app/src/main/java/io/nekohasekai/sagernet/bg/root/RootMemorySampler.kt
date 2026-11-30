package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonObject

internal object RootMemoryPolicy {
    data class Process(val supervisorPid: Int, val corePid: Int)
    data class Measurement(val startTicks: Long, val pssBytes: Long)

    fun process(result: JsonObject?, owner: String): Process? = runCatching {
        if (RootHealth.parse(result, owner) != RootHealth.RUNNING) return null
        val snapshot = result?.getAsJsonObject("snapshot") ?: return null
        if (snapshot.get("coreType")?.asString != "sing-box") return null
        val supervisor = snapshot.get("supervisorPid")?.asString?.toIntOrNull() ?: return null
        val core = snapshot.get("corePid")?.asString?.toIntOrNull() ?: return null
        if (supervisor <= 0 || core <= 0 || supervisor == core) return null
        Process(supervisor, core)
    }.getOrNull()

    fun measurement(output: String, expectedStart: Long?): Measurement? {
        val fields = output.trim().split(Regex("\\s+"))
        if (fields.size != 2) return null
        val start = fields[0].toLongOrNull()?.takeIf { it > 0L } ?: return null
        val kb = fields[1].toLongOrNull()?.takeIf { it in 1L..Long.MAX_VALUE / 1024L } ?: return null
        if (expectedStart != null && start != expectedStart) return null
        return Measurement(start, kb * 1024L)
    }
}

/** Read only the native supervisor's identified child, never enumerate /proc.
 * One bounded su call per cached measurement; refresh status on a cache miss.
 * A PID is a read-only hint, not authorization to manipulate any process.
 */
internal class RootMemorySampler {
    private data class Identity(val process: RootMemoryPolicy.Process, val startTicks: Long)
    private var identity: Identity? = null

    @Synchronized
    fun read(): Long? {
        val previous = identity
        if (previous != null) {
            measure(previous.process, previous.startTicks)?.let { return it.pssBytes }
            identity = null
            if (Thread.currentThread().isInterrupted) return null
        }
        val process = RootDaemon.memoryCoreProcess() ?: return null
        val measured = measure(process, null) ?: return null
        identity = Identity(process, measured.startTicks)
        return measured.pssBytes
    }

    private fun measure(process: RootMemoryPolicy.Process, expectedStart: Long?): RootMemoryPolicy.Measurement? {
        val configs = listOf(RootDaemon.configPath, RootBoot.bootCoreConfigPath, RootBoot.runtimeBootCorePath)
        val quoted = configs.joinToString(" ") { "-e " + RootShell.q(it) }
        val expected = expectedStart?.toString().orEmpty()
        val script = """
            p=/proc/${process.corePid}
            parent=${process.supervisorPid}
            expected=${RootShell.q(expected)}
            identity() {
                raw=${'$'}(cat "${'$'}p/stat" 2>/dev/null) || return 1
                rest=${'$'}{raw##*) }
                printf '%s\n' "${'$'}rest" | awk -v parent="${'$'}parent" '${'$'}2 == parent && ${'$'}20 ~ /^[0-9]+${'$'}/ {print ${'$'}20}'
            }
            before=${'$'}(identity)
            [ -n "${'$'}before" ] || exit 1
            [ -z "${'$'}expected" ] || [ "${'$'}before" = "${'$'}expected" ] || exit 1
            exe=${'$'}(readlink "${'$'}p/exe" 2>/dev/null) || exit 1
            case "${'$'}exe" in */sing-box|*/libsingbox.so) ;; *) exit 1 ;; esac
            tr '\000' '\n' < "${'$'}p/cmdline" | grep -Fx $quoted >/dev/null || exit 1
            pss=${'$'}(awk '/^Pss:/ {print ${'$'}2; exit}' "${'$'}p/smaps_rollup" 2>/dev/null) || exit 1
            after=${'$'}(identity)
            [ "${'$'}before" = "${'$'}after" ] && [ -n "${'$'}pss" ] || exit 1
            printf '%s %s\n' "${'$'}before" "${'$'}pss"
        """.trimIndent()
        val result = RootShell.run(script, timeoutMs = 3000)
        return if (result.ok) RootMemoryPolicy.measurement(result.out, expectedStart) else null
    }
}
