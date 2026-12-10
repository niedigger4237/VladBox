package com.niefigger.hub.ui.profile.testing

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.AbstractBean

/** A single completion owner receives only results published before the batch closes. */
internal class LegacyPingResults {
    data class Result(
        val profileId: Long, val groupId: Long, val type: Int,
        val testedBean: AbstractBean, val status: Int, val ping: Int, val error: String?,
    )

    private val completed = LinkedHashMap<Long, Result>()
    private var closed = false

    /** testedBean is the worker-owned clone captured before probing. */
    @Synchronized
    fun record(profile: ProxyEntity, testedBean: AbstractBean) {
        if (closed) return
        completed[profile.id] = Result(profile.id, profile.groupId, profile.type,
            testedBean, profile.status, profile.ping, profile.error)
    }

    /** Null means another completion or cancellation already claimed the batch. */
    @Synchronized
    fun finish(): List<Result>? {
        if (closed) return null
        closed = true
        return completed.values.toList().also { completed.clear() }
    }
}
