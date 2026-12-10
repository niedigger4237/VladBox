package com.niefigger.hub.generator

import com.niefigger.hub.ui.generator.common.PreviewText
import org.junit.Assert.*
import org.junit.Test

class PreviewTextTest {
    @Test fun smallConfigurationsRemainUnchanged() {
        val source = "[Interface]\nAddress = 192.0.2.1/32\n"
        assertSame(source, PreviewText.prefix(source))
    }

    @Test fun largePreviewsAreBoundedWithoutChangingSource() {
        val source = "x".repeat(PreviewText.MAX_CHARS + 500)
        assertEquals(PreviewText.MAX_CHARS, PreviewText.prefix(source).length)
        assertEquals(PreviewText.MAX_CHARS + 500, source.length)
        val lines = "a\n".repeat(300)
        val preview = PreviewText.prefix(lines)
        assertEquals(PreviewText.MAX_LINES, preview.lineSequence().count())
        assertTrue(lines.startsWith(preview))
    }

    @Test fun doesNotSplitSurrogatePair() {
        val source = "x".repeat(PreviewText.MAX_CHARS - 1) + "\uD83D\uDE00"
        assertEquals(PreviewText.MAX_CHARS - 1, PreviewText.prefix(source).length)
    }
}
