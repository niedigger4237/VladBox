package com.niefigger.hub.ui.generator.common

/** Limit UI text layout work; exported content is never changed. */
internal object PreviewText {
    const val MAX_CHARS = 16384
    const val MAX_LINES = 200

    fun prefix(text: String): String {
        var end = minOf(text.length, MAX_CHARS)
        var lines = 1
        for (i in 0 until end) {
            if (text[i] == '\n' && ++lines > MAX_LINES) {
                end = i
                break
            }
        }
        if (end < text.length && end > 0 && text[end - 1].isHighSurrogate()) end--
        return if (end == text.length) text else text.substring(0, end)
    }
}
