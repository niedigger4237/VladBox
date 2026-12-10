package com.niefigger.hub.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonImport
import com.niefigger.hub.config.wireguard.proton.ProtonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.CharacterCodingException

class ProtonImportTest {
    private fun read(bytes: ByteArray, remaining: Int = ProtonImport.MAX_BYTES) =
        ByteArrayInputStream(bytes).use { ProtonImport.read(it, remaining) }

    @Test fun preservesUtf8AndBom() {
        val text = "\uFEFF# 日本語\r\n[Interface]\r\n"
        assertEquals(text, read(text.toByteArray(Charsets.UTF_8)))
    }

    @Test fun checksActualBytesAndRemainingBudget() {
        assertEquals(ProtonImport.MAX_BYTES, read(ByteArray(ProtonImport.MAX_BYTES) { 65 }).length)
        for ((size, budget) in listOf(
            (ProtonImport.MAX_BYTES + 1) to ProtonImport.MAX_BYTES,
            9 to 8
        )) {
            try {
                read(ByteArray(size) { 65 }, budget)
                fail("Size limit was not enforced")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test fun rejectsMalformedUtf8() {
        try {
            read(byteArrayOf(0xc3.toByte(), 0x28))
            fail("Malformed UTF-8 accepted")
        } catch (_: CharacterCodingException) {
            // expected
        }
    }

    @Test fun rejectsEmptyFilesAndClipboard() {
        for (text in listOf("", " \r\n\t")) {
            try {
                read(text.toByteArray())
                fail("Empty file accepted")
            } catch (_: IllegalArgumentException) {
                // expected
            }
            try {
                ProtonImport.append(emptyList(), ProtonParser.Source("test.conf", text))
                fail("Empty clipboard accepted")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test fun clipboardLimitsCountAndUtf8Bytes() {
        val source = ProtonParser.Source("test.conf", "[Interface]")
        assertEquals(listOf(source), ProtonImport.append(emptyList(), source))
        try {
            ProtonImport.append(List(ProtonImport.MAX_FILES) { source }, source)
            fail("Too many files accepted")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        val wide = "é".repeat(ProtonImport.MAX_BYTES / 2 + 1)
        try {
            ProtonImport.append(emptyList(), source.copy(text = wide))
            fail("Too many UTF-8 bytes accepted")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun clipboardRespectsCombinedBudget() {
        val large = ProtonParser.Source("large.conf", "x".repeat(ProtonImport.MAX_BYTES))
        val full = List(ProtonImport.MAX_BATCH_BYTES / ProtonImport.MAX_BYTES) { large }
        try {
            ProtonImport.append(full, ProtonParser.Source("extra.conf", "x"))
            fail("Combined budget exceeded")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
    @Test fun utf8SizeMatchesEncodingWithoutCopyingPayload() {
        for (text in listOf("", "ASCII", "\uFEFF", "кириллица", "日本語", "\uD83D\uDE00",
            "aé日本\uD83D\uDE00\r\n", "é".repeat(ProtonImport.MAX_BYTES / 2))) {
            assertEquals(text.toByteArray(Charsets.UTF_8).size, ProtonImport.size(text))
        }
        for (invalid in listOf("\uD800", "\uDC00", "x\uD800y")) {
            assertThrows(IllegalArgumentException::class.java) { ProtonImport.size(invalid) }
        }
    }

    @Test fun importRejectsNonProgressingStream() {
        val input = object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        assertThrows(IllegalArgumentException::class.java) { ProtonImport.read(input) }
    }
}
