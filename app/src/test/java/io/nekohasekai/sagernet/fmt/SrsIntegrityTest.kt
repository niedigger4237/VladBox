package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream

class SrsIntegrityTest {
    private fun fixture(version: Int = 5, payload: ByteArray = byteArrayOf(0)): ByteArray {
        val output = ByteArrayOutputStream()
        output.write(byteArrayOf(83, 82, 83, version.toByte()))
        DeflaterOutputStream(output).use { it.write(payload) }
        return output.toByteArray()
    }

    private fun valid(bytes: ByteArray, limit: Long = SrsIntegrity.MAX_EXPANDED_BYTES) =
        bytes.inputStream().use { SrsIntegrity.valid(it, limit) }

    @Test fun onlyPinnedVersionsAndCompleteStreamsAreAccepted() {
        for (version in 1..5) assertTrue(valid(fixture(version)))
        for (version in listOf(0, 6, 255)) assertFalse(valid(fixture(version)))
        val original = fixture()
        for (size in original.indices) assertFalse("prefix length $size", valid(original.copyOf(size)))
        assertFalse(valid(original.copyOf().apply { this[0] = 0 }))
        assertFalse(valid(original.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }))
        assertFalse(valid(original + byteArrayOf(0)))
        assertFalse(valid(fixture(payload = byteArrayOf())))
    }

    @Test fun decompressionBudgetIsEnforced() {
        val payload = fixture(payload = ByteArray(16384))
        assertTrue(valid(payload, 16384))
        assertFalse(valid(payload, 16383))
    }
}
