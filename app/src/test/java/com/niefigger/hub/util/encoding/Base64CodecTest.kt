package com.niefigger.hub.util.encoding

import java.util.Base64
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Base64CodecTest {
    @Test
    fun matchesJavaForBothAlphabetsAndPaddingForms() {
        val random = Random(21)
        for (length in 0..256) {
            val bytes = random.nextBytes(length)
            val standard = Base64.getEncoder().encodeToString(bytes)
            val url = Base64.getUrlEncoder().encodeToString(bytes)
            assertEquals(standard, Base64Codec.encode(bytes))
            assertEquals(url.trimEnd('='), Base64Codec.encodeUrlWithoutPadding(bytes))
            assertArrayEquals(bytes, Base64Codec.decode(standard))
            assertArrayEquals(bytes, Base64Codec.decode(standard.trimEnd('=')))
            assertArrayEquals(bytes, Base64Codec.decodeUrl(url))
            assertArrayEquals(bytes, Base64Codec.decodeUrl(url.trimEnd('=')))
        }
    }

    @Test
    fun acceptsLegacyUnusedBitsButRejectsInvalidSyntax() {
        for (text in listOf("AB", "AB==", "AAB", "AAB=", "+/9=")) {
            assertArrayEquals(Base64.getDecoder().decode(text), Base64Codec.decode(text))
        }
        for (text in listOf("AB", "AB==", "AAB", "AAB=", "-_9=")) {
            assertArrayEquals(Base64.getUrlDecoder().decode(text), Base64Codec.decodeUrl(text))
        }
        for (text in listOf("A", "=", "=AA=", "AA=", "AA==A", "AAA==", "AAAA=", "AA\n", " AAB", "AAé")) {
            assertThrows(text, IllegalArgumentException::class.java) { Base64Codec.decode(text) }
            assertThrows(text, IllegalArgumentException::class.java) { Base64Codec.decodeUrl(text) }
        }
        assertThrows(IllegalArgumentException::class.java) { Base64Codec.decode("-_8=") }
        assertThrows(IllegalArgumentException::class.java) { Base64Codec.decodeUrl("+/8=") }
    }
}
