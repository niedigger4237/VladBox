package com.niefigger.hub.fmt.importing

import java.io.ByteArrayOutputStream
import java.io.InputStream

internal object ProfileFile {
    /** Bound actual bytes even when the content provider reports an unknown or false size. */
    fun read(input: InputStream, limit: Int = 8 * 1024 * 1024): String {
        val buffer = ByteArray(8192)
        val output = ByteArrayOutputStream()
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
            if (count < 0) break
            require(count in 1..(limit - output.size())) { "Profile file exceeds size limit" }
            output.write(buffer, 0, count)
        }
        return output.toString("UTF-8").removePrefix("\uFEFF")
    }
}
