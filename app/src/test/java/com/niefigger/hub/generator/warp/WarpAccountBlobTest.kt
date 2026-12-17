package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.WarpConfExporter
import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class WarpAccountBlobTest {
    @Test fun previewAlsoMasksAndroidEscapedBase64() {
        val key = "ab/cd/ef="
        val text = "{\"privateKey\":\"ab\\/cd\\/ef=\"}"
        val output = WarpConfExporter.Output("test.json", text, key)
        assertFalse(output.previewText().contains("ab\\/cd"))
        assertTrue(output.previewText().contains("<hidden>"))
        assertEquals(text, output.previewText(true))
    }

    @Test fun readsExactBoundAndRejectsOversizedOrShortInput() {
        val max = WarpAccountCodec.MAX_ENCRYPTED_SIZE
        val valid = ByteArray(max) { 7 }
        assertArrayEquals(valid, WarpAccountBlob.read(ByteArrayInputStream(valid), 29))
        assertThrows(IllegalStateException::class.java) {
            WarpAccountBlob.read(ByteArrayInputStream(ByteArray(max + 1)), 1)
        }
        assertThrows(IllegalStateException::class.java) {
            WarpAccountBlob.read(ByteArrayInputStream(ByteArray(28)), 29)
        }
    }
}
