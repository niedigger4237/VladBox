package io.nekohasekai.sagernet.fmt

import java.io.InputStream
import java.io.OutputStream

internal object SrsTransfer {
    /** Check before writing, including streams without a known length. */
    fun copy(input: InputStream, output: OutputStream,
             limit: Long = SrsIntegrity.MAX_FILE_BYTES,
             checkActive: () -> Unit = {}): Long {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count == -1) break
            check(count > 0) { "Invalid SRS input stream" }
            require(count.toLong() <= limit - total) { "SRS exceeds size limit" }
            output.write(buffer, 0, count)
            total += count
        }
        checkActive()
        require(total > 0) { "Empty SRS file" }
        return total
    }
}
