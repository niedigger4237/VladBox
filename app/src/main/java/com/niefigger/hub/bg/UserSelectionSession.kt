package com.niefigger.hub.bg

import androidx.room.InvalidationTracker
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.database.UserAutoSelectStore
import com.niefigger.hub.fmt.ConfigBuildResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun ConfigBuildResult.selectionsCurrent() = UserAutoSelectStore.matches(userSelectionDigests, selectionValidation)

/** Catch committed changes even when a broadcast was missed or an inactive Selector entry changed. */
internal fun BaseService.Interface.watchUserSelections() {
    val owner = requireNotNull(data.proxy)
    val config = owner.config
    if (config.userSelectionDigests.isEmpty()) return
    data.userSelectionJob?.cancel()
    data.userSelectionJob = data.binder.launch {
        val changes = callbackFlow<Unit> {
            // Initial emission also closes the gap between the startup check and registration.
            val tracker = HubDatabase.instance.invalidationTracker
            val observer = object : InvalidationTracker.Observer("user_auto_select", "proxy_entities", "proxy_groups") {
                override fun onInvalidated(tables: Set<String>) {
                    trySend(Unit)
                }
            }
            tracker.addObserver(observer)
            trySend(Unit)
            awaitClose { tracker.removeObserver(observer) }
        }
        observeSelectionValidity(changes,
            current = { config.selectionsCurrent() },
            ownsSession = { data.proxy === owner && !data.destroyed && data.state.canStop },
            stop = { stopRunner(false) },
            rebuild = {
                data.handleSelectorConfigurationChange(this@watchUserSelections, longArrayOf(),
                    config.userSelectionDigests.keys.toLongArray(), false)
            })
    }
}

/** A burst represents one immutable runtime. Unsubscribe before requesting its replacement. */
internal suspend fun observeSelectionValidity(
    changes: Flow<Unit>, current: suspend () -> Boolean, ownsSession: () -> Boolean,
    stop: () -> Unit, rebuild: () -> Unit,
) {
    val action = try {
        changes.conflate().first { withContext(Dispatchers.IO) { !current() } }
        rebuild
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        // A failed observer cannot continue to vouch for this session.
        stop
    }
    currentCoroutineContext().ensureActive()
    if (ownsSession()) action()
}
