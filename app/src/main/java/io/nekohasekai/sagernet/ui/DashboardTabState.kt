package io.nekohasekai.sagernet.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Presentation state only; never retain a live connection, rule or proxy snapshot. */
internal class DashboardTabState {
    var tab by mutableStateOf(0)
    val overviewScroll = ScrollState(0)
    var memoryExpanded by mutableStateOf(false)
    val connections = Search()
    val rules = Search()
    var routeFilter by mutableStateOf("All")
        private set
    var selectedGroup by mutableStateOf<String?>(null)
    private val proxyLists = LinkedHashMap<String, LazyListState>(16, 0.75f, true)
    private var sessionId = 0L

    class Search {
        var open by mutableStateOf(false)
            private set
        var query by mutableStateOf("")
            private set
        var listState by mutableStateOf(LazyListState())
            private set

        fun setOpen(value: Boolean) {
            open = value
            if (!value) setQuery("")
        }

        fun setQuery(value: String) {
            if (query == value) return
            query = value
            resetList()
        }

        fun resetList() { listState = LazyListState() }
    }

    fun changeRouteFilter(value: String) {
        if (routeFilter == value) return
        routeFilter = value
        connections.resetList()
    }

    fun toggleSearch() {
        when (tab) {
            1 -> connections.setOpen(!connections.open)
            3 -> rules.setOpen(!rules.open)
            else -> {
                tab = 1
                connections.setOpen(true)
            }
        }
    }

    // A bounded, per-group scroll history; group contents remain live.
    fun proxyList(name: String): LazyListState {
        proxyLists[name]?.let { return it }
        if (proxyLists.size >= 16) proxyLists.remove(proxyLists.keys.first())
        return LazyListState().also { proxyLists[name] = it }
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
