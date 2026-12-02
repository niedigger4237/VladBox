package io.nekohasekai.sagernet.fmt

import java.io.InputStream
import java.util.zip.Inflater

/** SRS envelope supported by the pinned sing-box core (versions 1..5).
 * Stream to fixed buffers: verify zlib EOF/checksum without allocating the
 * expanded database. Semantic parsing is performed by a separate core process. */
internal object SrsIntegrity {
    const val MAX_FILE_BYTES = 32L * 1024 * 1024
    const val MAX_EXPANDED_BYTES = 64L * 1024 * 1024

    fun valid(input: InputStream, maxExpanded: Long = MAX_EXPANDED_BYTES): Boolean =
        runCatching {
            require(input.read() == 0x53 && input.read() == 0x52 &&
                input.read() == 0x53 && input.read() in 1..5)
            val inflater = Inflater()
            try {
                val compressed = ByteArray(8192)
                val expanded = ByteArray(8192)
                var totalIn = 4L
                var totalOut = 0L
                while (!inflater.finished()) {
                    if (inflater.needsInput()) {
                        val count = input.read(compressed)
                        require(count > 0) { "Truncated SRS stream" }
                        totalIn += count
                        require(totalIn <= MAX_FILE_BYTES) { "SRS file too large" }
                        inflater.setInput(compressed, 0, count)
                    }
                    val count = inflater.inflate(expanded)
                    totalOut += count
                    require(totalOut <= maxExpanded) { "Expanded SRS too large" }
                    require(!inflater.needsDictionary()) { "Unexpected SRS dictionary" }
                    require(count != 0 || inflater.finished() || inflater.needsInput()) { "Invalid SRS stream" }
                }
                // Exactly one complete zlib stream; never accept appended data.
                totalOut > 0 && inflater.remaining == 0 && input.read() == -1
            } finally {
                inflater.end()
            }
        }.getOrDefault(false)
}
