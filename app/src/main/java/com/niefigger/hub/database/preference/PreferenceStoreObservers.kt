package com.niefigger.hub.database.preference

import androidx.preference.PreferenceDataStore
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot

/** Compose observation and synchronous listener delivery for one preference store. */
internal class PreferenceStoreObservers(private val observable: Boolean) {
    private val revision = mutableStateOf(0L)
    private val revisionLock = Any()

    // Reading from a composable subscribes that exact composition scope.
    val observableRevision: Long get() = if (observable) revision.value else 0L

    fun observeRead() {
        if (observable) revision.value
    }

    fun invalidate() {
        if (!observable) return
        synchronized(revisionLock) {
            Snapshot.withMutableSnapshot { revision.value = revision.value + 1 }
        }
    }

    private val listeners = HashSet<OnPreferenceDataStoreChangeListener>()
    fun fireChangeListener(store: PreferenceDataStore, key: String) {
        invalidate()
        val listeners = synchronized(listeners) {
            listeners.toList()
        }
        listeners.forEach { it.onPreferenceDataStoreChanged(store, key) }
    }

    fun registerChangeListener(listener: OnPreferenceDataStoreChangeListener) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    fun unregisterChangeListener(listener: OnPreferenceDataStoreChangeListener) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }
}
