package com.niefigger.hub.ui.profile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.ui.compose.ChainEditorEntry

/** Retained draft: occurrence keys distinguish repeated references to the same profile. */
internal class ChainEditorState {
    private val entries = mutableStateListOf<ChainEditorEntry>()
    val profiles: List<ChainEditorEntry> get() = entries
    private var nextKey = 0L
    var missingIds by mutableStateOf<List<Long>>(emptyList())
        private set
    var loaded by mutableStateOf(false)
        private set

    class Pick(val replacementKey: Long?)
    private var pendingPick: Pick? = null

    private fun newEntry(profile: ProxyEntity) = ChainEditorEntry(nextKey++, profile)

    fun load(ids: List<Long>, found: Map<Long, ProxyEntity>) {
        if (loaded) return
        Snapshot.withMutableSnapshot {
            entries.addAll(ids.mapNotNull { found[it]?.let(::newEntry) })
            missingIds = ids.filter { it !in found }
            loaded = true
        }
    }

    fun beginPick(index: Int): Pick? {
        if (!loaded || pendingPick != null || (index != -1 && index !in entries.indices)) return null
        return Pick(entries.getOrNull(index)?.key).also { pendingPick = it }
    }

    fun currentPick(): Pick? = pendingPick

    fun cancelPick(pick: Pick) {
        if (pendingPick === pick) pendingPick = null
    }

    fun applyPick(pick: Pick, profile: ProxyEntity): Boolean {
        if (pendingPick !== pick) return false
        pendingPick = null
        if (pick.replacementKey == null) entries.add(newEntry(profile))
        else {
            val index = entries.indexOfFirst { it.key == pick.replacementKey }
            if (index < 0) return false
            entries[index] = newEntry(profile)
        }
        return true
    }

    fun discardMissing(): Boolean {
        if (missingIds.isEmpty()) return false
        missingIds = emptyList()
        return true
    }

    fun restore(index: Int, entry: ChainEditorEntry): Boolean {
        if (!loaded || entries.any { it.key == entry.key }) return false
        entries.add(index.coerceIn(0, entries.size), entry)
        return true
    }

    fun move(from: Int, to: Int): Boolean {
        if (from !in entries.indices || to !in entries.indices || from == to) return false
        Snapshot.withMutableSnapshot { entries.add(to, entries.removeAt(from)) }
        return true
    }

    fun remove(index: Int): Boolean {
        if (index !in entries.indices) return false
        entries.removeAt(index)
        return true
    }

    fun idsForSave(): List<Long> {
        require(loaded && missingIds.isEmpty() && entries.isNotEmpty()) { "Chain is incomplete" }
        return entries.map { it.profile.id }
    }
}
