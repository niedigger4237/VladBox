package com.niefigger.hub.generator.warp

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Never allocate an unbounded buffer from an account file, even if it changes while open. */
internal object WarpAccountBlob {
    fun read(input: InputStream, minSize: Int): ByteArray {
        val max = WarpAccountCodec.MAX_ENCRYPTED_SIZE
        require(minSize in 1..max)
        val buffer = ByteArray(4096)
        val result = ByteArrayOutputStream()
        try {
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, max - result.size() + 1))
                if (count < 0) break
                check(count > 0 && result.size() + count <= max) { "Invalid encrypted account size" }
                result.write(buffer, 0, count)
            }
            check(result.size() >= minSize) { "Invalid encrypted account size" }
            return result.toByteArray()
        } finally { buffer.fill(0) }
    }
}
