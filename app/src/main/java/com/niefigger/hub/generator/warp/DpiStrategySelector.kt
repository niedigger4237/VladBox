package com.niefigger.hub.generator.warp

import java.io.IOException
import java.util.concurrent.TimeUnit

internal object DpiStrategySelector {
    data class Strategy(val id: String, val arguments: List<String>, val name: String = id)
    data class Match(val strategy: Strategy, val latencyMs: Long)

    fun <Session : AutoCloseable, T> withWorkingStrategy(
        strategies: List<Strategy>,
        preferredId: String?,
        open: (Strategy) -> Session,
        checkCancelled: () -> Unit,
        progress: (Int, Int, Strategy) -> Unit,
        probe: (Session) -> Boolean,
        use: (Match, Session) -> T
    ): T {
        val ordered = strategies.distinctBy { it.id }.sortedBy { it.id != preferredId }
        for ((index, strategy) in ordered.withIndex()) {
            checkCancelled()
            progress(index + 1, ordered.size, strategy)
            checkCancelled()
            val session = try {
                open(strategy)
            } catch (_: IOException) {
                checkCancelled()
                continue
            }
            var failure: Throwable? = null
            try {
                checkCancelled()
                val start = System.nanoTime()
                val working = try {
                    probe(session)
                } catch (_: IOException) {
                    false
                }
                checkCancelled()
                if (working) {
                    val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                    val result = use(Match(strategy, elapsed), session)
                    checkCancelled()
                    return result
                }
            } catch (e: Throwable) {
                failure = e
                throw e
            } finally {
                try {
                    session.close()
                } catch (cleanup: Exception) {
                    // A failed native stop is fatal, even when the request
                    // also failed. Do not allow a transport retry to start
                    // another engine while its predecessor may still own state.
                    val fatal = IllegalStateException("Unable to close ByeDPI session", cleanup)
                    failure?.let { if (it !== cleanup) fatal.addSuppressed(it) }
                    throw fatal
                }
            }
        }
        checkCancelled()
        throw IOException("No working ByeDPI strategy for Cloudflare WARP")
    }
}
