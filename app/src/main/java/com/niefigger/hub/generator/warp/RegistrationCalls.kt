package com.niefigger.hub.generator.warp

import okhttp3.Call
import java.util.concurrent.CancellationException

internal class RegistrationCalls {
    @Volatile private var cancelled = false
    private var active: Call? = null

    fun checkCancelled() {
        if (cancelled) throw CancellationException()
    }

    fun cancel() {
        val call = synchronized(this) {
            cancelled = true
            active
        }
        call?.cancel()
    }

    fun <T> execute(call: Call, read: (okhttp3.Response) -> T): T {
        synchronized(this) {
            checkCancelled()
            active = call
        }
        try {
            return call.execute().use(read)
        } finally {
            synchronized(this) { active = null }
            checkCancelled()
        }
    }
}
