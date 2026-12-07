package com.niefigger.hub.bg.root

import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader

class RootWatchLineReaderTest {
    @Test fun readsOneFrameAtATimeIncludingEmptyFrames() {
        StringReader("first\n\nlast\n").use { input ->
            assertEquals("first", readRootWatchLine(input))
            assertEquals("", readRootWatchLine(input))
            assertEquals("last", readRootWatchLine(input))
            assertNull(readRootWatchLine(input))
        }
    }

    @Test fun discardsUnterminatedFrameAtEof() {
        StringReader("partial").use { assertNull(readRootWatchLine(it)) }
        StringReader("").use { assertNull(readRootWatchLine(it)) }
    }

    @Test fun acceptsExactlyTheDecoderLimitWithNewline() {
        val line = "x".repeat(RootWatchDecoder.MAX_LINE)
        StringReader(line + "\nnext\n").use { input ->
            assertEquals(line, readRootWatchLine(input))
            assertEquals("next", readRootWatchLine(input))
        }
    }

    @Test fun rejectsOverflowAtFirstExcessCharacter() {
        val line = "x".repeat(RootWatchDecoder.MAX_LINE)
        StringReader(line + "y\nnext\n").use { input ->
            assertNull(readRootWatchLine(input))
            assertEquals(10, input.read())
        }
    }

    @Test fun preservesCarriageReturnAndUnicodeCodeUnits() {
        StringReader("тест\r\n").use {
            assertEquals("тест\r", readRootWatchLine(it))
        }
        val pair = "\uD83D\uDE00"
        StringReader(pair + "\n").use {
            assertEquals(pair, readRootWatchLine(it))
        }
    }
}
