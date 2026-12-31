package com.niefigger.hub.bg

import android.util.Log
import com.niefigger.hub.util.logging.Logs
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** One instance per VPN startup. Main writes, native socket callbacks read. */
internal class HandshakeUnderlay<T : Any> {
    private companion object {
        val nextEpoch = AtomicLong()
    }

    // A new owner of the same network must never validate an older socket.
    private val epoch = nextEpoch.incrementAndGet()

    fun generation(current: T?): Long =
        if (current != null && network == current) epoch else 0L

    private val firstObservation = CompletableDeferred<Unit>()
    private var observed = false
    private var latest: T? = null
    private var pinned = false

    @Volatile
    var network: T? = null
        private set

    // Never inherit the preceding session's network. An explicit loss wins
    // over the pre-TUN snapshot, even if the same handle reappears later.
    fun observe(value: T?): Boolean {
        observed = true
        latest = value
        if (pinned && value != network) network = null
        firstObservation.complete(Unit)
        return !pinned || network != null
    }

    suspend fun prepare(snapshot: () -> T?, eligible: (T) -> Boolean): T? {
        if (pinned) return null
        val current = if (observed) null else snapshot()?.takeIf(eligible)
        if (!observed && current == null) {
            // No TUN or native handshake yet. Yield Main for the initial callback.
            withTimeoutOrNull(1_000L) { firstObservation.await() }
        }
        return pin({ current }, eligible)
    }

    internal fun pin(snapshot: () -> T?, eligible: (T) -> Boolean): T? {
        if (pinned) return null
        val candidate = if (observed) latest else snapshot()
        pinned = true
        network = candidate?.takeIf(eligible)
        return network
    }

    fun invalidate() {
        pinned = true
        network = null
        firstObservation.complete(Unit)
    }
}

internal fun logHandshakeSocket(event: String) {
    // Fixed operation/result codes only. Do not forward exception text or the handle.
    runCatching { Log.i("HubHD3", event) }
    runCatching { Logs.i(event) }
}

internal fun failHandshakeSocketOwner(): Nothing {
    val event = "HD3 socket=OWNER result=MISSING errno=0"
    logHandshakeSocket(event)
    throw IOException(event)
}
