package io.nekohasekai.sagernet.fmt

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Content identity, not a claim of upstream authenticity or release version. */
internal object SrsMetadata {
    data class Identity(val format: Int, val sha256: String)
    fun identity(input: InputStream): Identity {
        val header = ByteArray(4)
        for (i in header.indices) {
            val byte = input.read()
            require(byte >= 0) { "Truncated SRS" }
            header[i] = byte.toByte()
        }
        require(header[0] == 83.toByte() && header[1] == 82.toByte() &&
            header[2] == 83.toByte() && header[3].toInt() in 1..5) { "Invalid SRS header" }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(header)
        val buffer = ByteArray(8192)
        var total = 4L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(count > 0)
            total += count
            require(total <= SrsIntegrity.MAX_FILE_BYTES) { "SRS exceeds size limit" }
            digest.update(buffer, 0, count)
        }
        return Identity(header[3].toInt(),
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
    }

    fun identity(file: File): Identity = file.inputStream().buffered().use(::identity)

    fun describe(label: String, identity: Identity): String =
        "${label.substringBefore(" | SRS v").take(200)} | SRS v${identity.format} | SHA-256 ${identity.sha256}"

    /** Preserve a known label (including a bundled revision), but fill legacy
     * metadata from the bytes. Never change the SRS payload just for display. */
    fun complete(previous: String?, fallbackLabel: String, identity: Identity): String =
        describe(previous?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackLabel, identity)

    fun display(value: String): String = value.replace(Regex("SHA-256 ([0-9a-f]{12})[0-9a-f]{52}"), "SHA-256 $1")

    fun tile(value: String): String {
        val short = display(value)
        val index = short.indexOf(" | SRS v")
        return if (index >= 0) short.substring(index + 3) + " | " + short.substring(0, index) else short
    }

    /** Compare actual bytes, not mtime or a possibly stale sidecar. */
    fun sameContent(current: File, staged: File): Boolean =
        current.isFile && current.length() == staged.length() &&
            identity(current) == identity(staged)
}
