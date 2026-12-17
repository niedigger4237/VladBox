package com.niefigger.hub.config.wireguard.proton

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Shared import limits for Android SAF, Windows files and clipboard. */
internal object ProtonImport {
    const val MAX_FILES = 100
    const val MAX_BYTES = 1024 * 1024
    const val MAX_BATCH_BYTES = 16 * MAX_BYTES

    const val MAX_CATALOG_BYTES = 8 * MAX_BYTES

    fun readCatalog(input: InputStream): String = readBounded(input, MAX_CATALOG_BYTES)

    fun read(input: InputStream, remainingBytes: Int = MAX_BYTES): String =
        readBounded(input, minOf(MAX_BYTES, remainingBytes))

    private fun readBounded(input: InputStream, limit: Int): String {
        require(limit >= 0) { "Import size limit exceeded" }
        var bytes = ByteArray(minOf(8192, limit))
        val buffer = ByteArray(8192)
        var total = 0
        try {
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(n > 0) { "Import stream made no progress" }
                require(total + n <= limit) { "Import size limit exceeded" }
                if (total + n > bytes.size) {
                    val expanded = bytes.copyOf(minOf(limit, maxOf(total + n, bytes.size * 2)))
                    bytes.fill(0)
                    bytes = expanded
                }
                buffer.copyInto(bytes, total, 0, n)
                total += n
            }
            val decoded = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, 0, total))
            try {
                return decoded.toString().also { require(it.isNotBlank()) { "Empty configuration" } }
            } finally {
                if (decoded.hasArray()) decoded.array().fill('\u0000')
            }
        } finally {
            buffer.fill(0)
            bytes.fill(0)
        }
    }

    fun size(text: String): Int {
        require(text.length <= MAX_BYTES) { "Configuration exceeds 1 MiB" }
        // Count UTF-8 bytes without allocating another full copy of the file.
        // Reject malformed UTF-16 instead of silently replacing a surrogate.
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val c = text[index++]
            bytes += when {
                c.code <= 0x7f -> 1
                c.code <= 0x7ff -> 2
                c.isHighSurrogate() -> {
                    require(index < text.length && text[index].isLowSurrogate()) { "Invalid Unicode in configuration" }
                    index++
                    4
                }
                c.isLowSurrogate() -> throw IllegalArgumentException("Invalid Unicode in configuration")
                else -> 3
            }
            require(bytes <= MAX_BYTES) { "Configuration exceeds 1 MiB" }
        }
        return bytes
    }

    fun append(sources: List<ProtonParser.Source>, source: ProtonParser.Source): List<ProtonParser.Source> {
        require(sources.size < MAX_FILES) { "Maximum 100 configurations" }
        require(source.text.isNotBlank()) { "Empty configuration" }
        require(sources.sumOf { size(it.text) } + size(source.text) <= MAX_BATCH_BYTES) {
            "Combined import exceeds 16 MiB"
        }
        return sources + source
    }
}
