package com.niefigger.hub.ui.dashboard

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Presentation state only; never retain a live connection, rule or proxy snapshot. */
internal class DashboardTabState {
    var tab by mutableIntStateOf(0)
    var overviewOffset = 0
    var memoryExpanded by mutableStateOf(false)
    val connections = Search()
    val rules = Search()
    companion object {
        const val ALL_ROUTES = "All"
    }

    var routeFilter by mutableStateOf(ALL_ROUTES)
        private set
    var selectedGroup by mutableStateOf<String?>(null)
    private val proxyLists = LinkedHashMap<String, Position>(16, 0.75f, true)
    private var sessionId = 0L

    // Keep only numbers, never layout/measure objects owned by a disposed view.
    class Position(var index: Int = 0, var offset: Int = 0)

    class Search {
        var open by mutableStateOf(false)
            private set
        var query by mutableStateOf("")
            private set
        var listState by mutableStateOf(Position())
            private set

        fun changeOpen(value: Boolean) {
            open = value
            if (!value) changeQuery("")
        }

        fun changeQuery(value: String) {
            if (query == value) return
            query = value
            resetList()
        }

        fun resetList() { listState = Position() }
    }

    fun changeRouteFilter(value: String) {
        if (routeFilter == value) return
        routeFilter = value
        connections.resetList()
    }

    fun toggleSearch() {
        when (tab) {
            1 -> connections.changeOpen(!connections.open)
            3 -> rules.changeOpen(!rules.open)
            else -> {
                tab = 1
                connections.changeOpen(true)
            }
        }
    }

    // A bounded, per-group scroll history; group contents remain live.
    fun proxyList(name: String): Position {
        proxyLists[name]?.let { return it }
        if (proxyLists.size >= 16) proxyLists.remove(proxyLists.keys.first())
        return Position().also { proxyLists[name] = it }
    }

    fun setSession(id: Long) {
        if (id == sessionId) return
        sessionId = id
        selectedGroup = null
        proxyLists.clear()
        connections.resetList()
        rules.resetList()
    }
}

@Composable
internal fun rememberDashboardListState(position: DashboardTabState.Position): LazyListState = key(position) {
    val state = rememberLazyListState(position.index, position.offset)
    fun save() {
        position.index = state.firstVisibleItemIndex
        position.offset = state.firstVisibleItemScrollOffset
    }
    LaunchedEffect(state) {
        snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
            .collect { (index, offset) -> position.index = index; position.offset = offset }
    }
    DisposableEffect(state) { onDispose { save() } }
    state
}

@Composable
internal fun rememberDashboardOverviewScroll(tabs: DashboardTabState): ScrollState {
    val state = rememberScrollState(tabs.overviewOffset)
    LaunchedEffect(state) { snapshotFlow { state.value }.collect { tabs.overviewOffset = it } }
    DisposableEffect(state) { onDispose { tabs.overviewOffset = state.value } }
    return state
}
