package com.niefigger.hub.ui.profile.list

import com.niefigger.hub.GroupOrder

/** Profile list presentation only; no database, Android view or service ownership. */
internal object ProfileListPresentationPolicy {
    fun <T> filteredIds(
        profiles: Map<Long, T>, query: String,
        name: (T) -> String, type: (T) -> String, address: (T) -> String,
    ): Set<Long> {
        val lower = query.lowercase()
        return profiles.filter {
            name(it.value).lowercase().contains(lower) ||
                type(it.value).lowercase().contains(lower) ||
                address(it.value).lowercase().contains(lower)
        }.keys
    }

    fun <T> sorted(
        profiles: List<T>, order: Int,
        name: (T) -> String, status: (T) -> Int, ping: (T) -> Int,
    ): List<T> = when (order) {
        GroupOrder.BY_NAME -> profiles.sortedBy { name(it) }
        GroupOrder.BY_DELAY -> profiles.sortedBy { if (status(it) == 1) ping(it) else 114514 }
        else -> profiles
    }
}
