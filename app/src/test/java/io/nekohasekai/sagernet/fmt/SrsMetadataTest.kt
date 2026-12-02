package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class SrsMetadataTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun fingerprintsActualContentsNotFileMetadata() {
        val a = folder.newFile("a.srs")
        val b = folder.newFile("b.srs")
        val bytes = byteArrayOf(83, 82, 83, 5, 1, 2, 3)
        a.writeBytes(bytes)
        b.writeBytes(bytes)
        val expected = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = SrsMetadata.identity(a)
        assertEquals(5, identity.format)
        assertEquals(expected, identity.sha256)
        assertTrue(SrsMetadata.sameContent(a, b))
        val stamp = b.lastModified()
        b.writeBytes(bytes.copyOf().apply { this[lastIndex] = 4 })
        b.setLastModified(stamp)
        assertFalse(SrsMetadata.sameContent(a, b))
        val description = SrsMetadata.describe("SagerNet", identity)
        assertTrue(description.contains(expected))
        assertEquals("SagerNet | SRS v5 | SHA-256 " + expected.take(12), SrsMetadata.display(description))
    }

    @Test fun rejectsInvalidHeader() {
        for (bytes in listOf(byteArrayOf(83, 82, 83), byteArrayOf(83, 82, 83, 6),
            byteArrayOf(0, 82, 83, 5))) {
            assertTrue(runCatching { SrsMetadata.identity(bytes.inputStream()) }.isFailure)
        }
    }
}
