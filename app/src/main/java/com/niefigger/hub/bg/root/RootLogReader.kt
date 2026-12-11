package com.niefigger.hub.bg.root

import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants

/** Same inode/offset protocol for both read transports. Do not forward partial
 * batches after a direct-access error; the root fallback starts at the old
 * offsets. Logs are redacted by RootDaemon, not by either transport. */
internal object RootLogReader {
    data class Chunk(val path: String, val inode: String, val start: Long, val bytes: ByteArray)
    private const val MAX_CHUNK = 65536

    fun read(files: List<String>, offsets: Map<String, Long>, identities: Map<String, String>): List<Chunk>? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            // The guarded root reader already implements the same inode and offset protocol.
            privileged(files, offsets, identities)
        } else {
            try {
                direct(files, offsets, identities)
            } catch (_: Exception) {
                privileged(files, offsets, identities)
            }
        }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O_MR1)
    private fun direct(files: List<String>, offsets: Map<String, Long>, identities: Map<String, String>): List<Chunk> {
        val dir = Os.lstat(RootRuntimeLayout.logs.absolutePath)
        check(OsConstants.S_ISDIR(dir.st_mode))
        return buildList {
            for (path in files) {
                val fd = try {
                    Os.open(path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
                        OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK, 0)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.ENOENT) continue
                    throw e
                }
                try {
                    val stat = Os.fstat(fd)
                    check(OsConstants.S_ISREG(stat.st_mode))
                    val inode = java.lang.Long.toUnsignedString(stat.st_ino)
                    val old = offsets[path] ?: 0L
                    val start = if (identities[path] != inode || stat.st_size < old) 0L else old
                    if (stat.st_size == start && identities[path] == inode && start == old) continue
                    val length = (stat.st_size - start).coerceIn(0, MAX_CHUNK.toLong()).toInt()
                    val bytes = ByteArray(length)
                    var used = 0
                    while (used < length) {
                        val n = Os.pread(fd, bytes, used, length - used, start + used)
                        if (n <= 0) break
                        used += n
                    }
                    add(Chunk(path, inode, start, if (used == length) bytes else bytes.copyOf(used)))
                } finally {
                    Os.close(fd)
                }
            }
        }
    }

    private fun privileged(files: List<String>, offsets: Map<String, Long>, identities: Map<String, String>): List<Chunk>? {
        val commands = mutableListOf<String>()
        for ((index, f) in files.withIndex()) {
            val off = offsets[f] ?: 0L
            val inode = identities[f].orEmpty()
            commands += """
                if [ ! -L ${RootShell.q(f)} ] && [ -f ${RootShell.q(f)} ]; then
                    meta=${'$'}(stat -c '%i %s' ${RootShell.q(f)} 2>/dev/null) || meta=''
                    if [ -n "${'$'}meta" ]; then
                        set -- ${'$'}meta
                        ino=${'$'}1; size=${'$'}2; start=$off
                        if [ "${'$'}ino" != ${RootShell.q(inode)} ] || [ "${'$'}size" -lt "${'$'}start" ]; then start=0; fi
                        if [ "${'$'}size" -gt "${'$'}start" ] || [ "${'$'}ino" != ${RootShell.q(inode)} ] || [ "${'$'}start" != "$off" ]; then
                            printf '%s %s %s ' $index "${'$'}ino" "${'$'}start"
                            tail -c +${'$'}((start+1)) ${RootShell.q(f)} | head -c 65536 | base64 | tr -d '\r\n'
                            printf '\n'
                        fi
                    fi
                fi
            """.trimIndent()
        }
        val result = RootShell.read(*commands.toTypedArray(), timeoutMs = 8000)
        if (!result.ok) return null
        return runCatching {
            result.out.lineSequence().filter { it.isNotBlank() }.map { line ->
                val fields = line.split(' ', limit = 4)
                require(fields.size >= 3)
                val path = files[fields[0].toInt()]
                val inode = fields[1]
                require(inode.isNotEmpty() && inode.all(Char::isDigit))
                val start = fields[2].toLong()
                require(start >= 0)
                val data = android.util.Base64.decode(fields.getOrElse(3) { "" }, android.util.Base64.DEFAULT)
                require(data.size <= MAX_CHUNK)
                Chunk(path, inode, start, data)
            }.toList()
        }.getOrNull()
    }
}
