package com.niefigger.hub.ui.profile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Full-config draft and bounded JSON history, owned only by the in-memory editor session. */
internal class CustomConfigEditorState(name: String, outbound: Boolean, json: String) {
    data class Draft(val name: String, val outbound: Boolean, val json: String)
    private data class State(val draft: Draft, val undo: List<String>, val redo: List<String>)
    private var state by mutableStateOf(State(Draft(name, outbound, json), emptyList(), emptyList()))

    val draft: Draft get() = state.draft
    val canUndo: Boolean get() = state.undo.isNotEmpty()
    val canRedo: Boolean get() = state.redo.isNotEmpty()

    fun rename(value: String): Boolean {
        val current = state
        if (current.draft.name == value) return false
        state = current.copy(draft = current.draft.copy(name = value))
        return true
    }

    fun setOutbound(value: Boolean): Boolean {
        val current = state
        if (current.draft.outbound == value) return false
        state = current.copy(draft = current.draft.copy(outbound = value))
        return true
    }

    fun updateJson(value: String): Boolean {
        val current = state
        if (current.draft.json == value) return false
        state = State(current.draft.copy(json = value),
            (current.undo + current.draft.json).takeLast(HISTORY_LIMIT), emptyList())
        return true
    }

    fun undo(): Boolean {
        val current = state
        val previous = current.undo.lastOrNull() ?: return false
        state = State(current.draft.copy(json = previous), current.undo.dropLast(1),
            (current.redo + current.draft.json).takeLast(HISTORY_LIMIT))
        return true
    }

    fun redo(): Boolean {
        val current = state
        val next = current.redo.lastOrNull() ?: return false
        state = State(current.draft.copy(json = next),
            (current.undo + current.draft.json).takeLast(HISTORY_LIMIT), current.redo.dropLast(1))
        return true
    }

    private companion object {
        const val HISTORY_LIMIT = 50
    }
}
