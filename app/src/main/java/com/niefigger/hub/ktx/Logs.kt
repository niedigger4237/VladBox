package com.niefigger.hub.ktx

import java.io.InputStream
import java.io.OutputStream

// Temporary source alias during the logging package migration; no wrapper stack frame.
typealias Logs = com.niefigger.hub.util.logging.Logs

fun InputStream.use(out: OutputStream) {
    use { input ->
        out.use { output ->
            input.copyTo(output)
        }
    }
}