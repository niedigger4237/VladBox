package com.niefigger.hub.bg.root

import java.io.Reader

/** Read one bounded newline-terminated watch frame; EOF or overflow ends the stream. */
internal fun readRootWatchLine(input: Reader): String? {
    val line = StringBuilder()
    while (true) {
        val c = input.read()
        if (c < 0) return null
        if (c == 10) break
        if (line.length >= RootWatchDecoder.MAX_LINE) return null
        line.append(c.toChar())
    }
    return line.toString()
}
