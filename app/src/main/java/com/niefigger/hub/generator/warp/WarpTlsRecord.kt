package com.niefigger.hub.generator.warp

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream

/** Reframe only the initial plaintext TLS ClientHello; handshake bytes are unchanged. */
internal object WarpTlsRecord {
    private const val HEADER = 5
    private const val MAX_PLAINTEXT = 16384

    private fun u8(bytes: ByteArray, at: Int) = bytes[at].toInt() and 255
    private fun u16(bytes: ByteArray, at: Int) = (u8(bytes, at) shl 8) or u8(bytes, at + 1)

    private fun serverNameMiddle(p: ByteArray): Int? {
        try {
            var i = 4 + 2 + 32
            i += 1 + u8(p, i)
            i += 2 + u16(p, i)
            i += 1 + u8(p, i)
            val end = i + 2 + u16(p, i)
            i += 2
            if (end > p.size) return null
            while (i + 4 <= end) {
                val type = u16(p, i)
                val length = u16(p, i + 2)
                val start = i + 4
                val next = start + length
                if (next > end) return null
                if (type == 0 && length >= 5 && u8(p, start + 2) == 0) {
                    val listLength = u16(p, start)
                    val nameLength = u16(p, start + 3)
                    if (listLength != length - 2 || nameLength < 2 ||
                        start + 5 + nameLength > next) return null
                    return start + 5 + nameLength / 2
                }
                i = next
            }
        } catch (_: IndexOutOfBoundsException) {
            return null
        }
        return null
    }

    fun split(record: ByteArray): ByteArray {
        if (record.size < HEADER + 2 || u8(record, 0) != 22 ||
            u8(record, 1) != 3 || u8(record, HEADER) != 1) return record
        val length = u16(record, 3)
        if (length != record.size - HEADER || length > MAX_PLAINTEXT) return record
        val payload = record.copyOfRange(HEADER, record.size)
        val cut = (serverNameMiddle(payload) ?: 1).coerceIn(1, length - 1)
        val output = ByteArray(record.size + HEADER)
        fun write(at: Int, offset: Int, count: Int) {
            record.copyInto(output, at, 0, 3)
            output[at + 3] = (count ushr 8).toByte()
            output[at + 4] = count.toByte()
            payload.copyInto(output, at + HEADER, offset, offset + count)
        }
        write(0, 0, cut)
        write(HEADER + cut, cut, length - cut)
        return output
    }

    /** No unbounded buffering; all bytes after the first record pass unchanged. */
    fun forward(input: InputStream, output: OutputStream) {
        val header = ByteArray(HEADER)
        val stream = DataInputStream(input)
        var count = 0
        while (count < HEADER) {
            val n = stream.read(header, count, HEADER - count)
            if (n < 0) {
                output.write(header, 0, count)
                output.flush()
                return
            }
            count += n
        }
        val length = u16(header, 3)
        if (u8(header, 0) == 22 && u8(header, 1) == 3 && length in 2..MAX_PLAINTEXT) {
            val record = header.copyOf(HEADER + length)
            stream.readFully(record, HEADER, length)
            output.write(split(record))
        } else {
            output.write(header)
        }
        output.flush()
        stream.copyTo(output)
        output.flush()
    }
}
