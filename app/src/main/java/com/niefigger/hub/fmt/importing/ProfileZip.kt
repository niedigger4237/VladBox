package com.niefigger.hub.fmt.importing

import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** Charge actual bytes, including directory payloads. Never drain a rejected entry via closeEntry. */
internal object ProfileZip {
    suspend fun read(zip: ZipInputStream, perFile: Int = 8 * 1024 * 1024, total: Int = 32 * 1024 * 1024,
                     consume: suspend (String, String) -> Unit) {
        val buffer = ByteArray(8192)
        var remaining = total
        var entries = 0
        while (true) {
            val entry = zip.nextEntry ?: break
            require(++entries <= 1024) { "Too many ZIP entries" }
            val output = ByteArrayOutputStream()
            var left = perFile
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                require(n <= left && n <= remaining) { "Decompressed ZIP size exceeds limit" }
                left -= n
                remaining -= n
                if (!entry.isDirectory) output.write(buffer, 0, n)
            }
            val text = output.toString("UTF-8").removePrefix("\uFEFF")
            if (text.isNotBlank()) consume(entry.name, text)
        }
    }
}
