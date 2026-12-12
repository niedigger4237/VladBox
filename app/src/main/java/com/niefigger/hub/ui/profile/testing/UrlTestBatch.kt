package com.niefigger.hub.ui.profile.testing

import com.niefigger.hub.bg.proto.ActiveProfileChangedException
import com.niefigger.hub.bg.proto.LatencyControlException
import com.niefigger.hub.bg.proto.LatencyPolicy
import com.niefigger.hub.plugin.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue

/** One batch retains the caller's coroutine context and worker admission policy. */
internal class UrlTestBatch<T>(profiles: Collection<T>) {
    private val queue = ConcurrentLinkedQueue(profiles)

    suspend fun run(workerCount: Int, process: suspend CoroutineScope.(T) -> Unit) {
        coroutineScope {
            repeat(workerCount) {
                launch {
                    while (isActive) {
                        val profile = queue.poll() ?: break
                        process(profile)
                    }
                }
            }
        }
    }
}

/** Null is a skipped result, not evidence that the remote profile is unavailable. */
internal object UrlTestOutcome {
    data class Result(val status: Int, val ping: Int, val error: String?)

    suspend fun probe(
        timeoutMessage: () -> String,
        refusedMessage: () -> String,
        readableMessage: (Exception) -> String,
        logControlFailure: (Exception) -> Unit,
        test: suspend () -> Int,
    ): Result? = try {
        Result(1, test(), null)
    } catch (e: com.niefigger.hub.bg.proto.AutoSelectManualTestUnsupportedException) {
        null
    } catch (e: ActiveProfileChangedException) {
        null
    } catch (e: PluginManager.PluginNotFoundException) {
        Result(2, 0, readableMessage(e))
    } catch (e: CancellationException) {
        throw e
    } catch (e: LatencyControlException) {
        logControlFailure(e)
        null
    } catch (e: Exception) {
        when (LatencyPolicy.failure(e)) {
            LatencyPolicy.Failure.TIMEOUT -> Result(2, 0, timeoutMessage())
            LatencyPolicy.Failure.REFUSED -> Result(2, 0, refusedMessage())
            else -> Result(3, 0, readableMessage(e))
        }
    }
}
