package com.niefigger.hub.ui.dashboard

import org.json.JSONObject

/** One active session only. Accessed on Main; cached snapshots are read-only. */
internal class DashboardSessionCache {
    private var session = 0L
    private var ruleEntry: Timed<List<DashboardRule>>? = null
    private var typesEntry: Timed<Map<String, String>>? = null
    private var profileEntry: JSONObject? = null

    data class Timed<T>(val value: T, val expiresAt: Long)
    companion object { const val TTL_MS = 30_000L }

    fun setSession(id: Long) {
        if (id == session) return
        session = id
        ruleEntry = null
        typesEntry = null
        profileEntry = null
    }

    private fun matches(id: Long) = id != 0L && id == session
    fun rules(id: Long, now: Long) = ruleEntry?.takeIf { matches(id) && now < it.expiresAt }
    fun types(id: Long, now: Long) = typesEntry?.takeIf { matches(id) && now < it.expiresAt }
    fun profiles(id: Long) = profileEntry?.takeIf { matches(id) }

    fun putRules(id: Long, now: Long, value: List<DashboardRule>) {
        if (matches(id)) ruleEntry = Timed(value, now + TTL_MS)
    }
    fun putTypes(id: Long, now: Long, value: Map<String, String>) {
        if (matches(id)) typesEntry = Timed(value, now + TTL_MS)
    }
    fun putProfiles(id: Long, value: JSONObject) {
        if (matches(id)) profileEntry = value
    }
    fun invalidateRules(id: Long) { if (matches(id)) ruleEntry = null }
    fun invalidateTypes(id: Long) { if (matches(id)) typesEntry = null }
    fun invalidateProfiles(id: Long) { if (matches(id)) profileEntry = null }
}
