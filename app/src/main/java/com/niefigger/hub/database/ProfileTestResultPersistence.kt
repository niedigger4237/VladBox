package com.niefigger.hub.database

import com.niefigger.hub.fmt.AbstractBean
import java.util.concurrent.Callable

/** Test metadata is committed only against the configuration actually tested. */
internal object ProfileTestResultPersistence {
    fun store(
        profileId: Long, groupId: Long, type: Int, testedBean: AbstractBean,
        status: Int, ping: Int, error: String?,
    ): Boolean = HubDatabase.instance.runInTransaction(Callable {
        storeIfCurrent(profileId, groupId, type, testedBean, status, ping, error,
            read = { HubDatabase.proxyDao.getById(it) },
            write = { id, group, state, delay, message ->
                HubDatabase.proxyDao.updateTestResult(id, group, state, delay, message)
            })
    })

    /** Caller owns the transaction encompassing the comparison and metadata write. */
    internal fun storeIfCurrent(
        profileId: Long, groupId: Long, type: Int, testedBean: AbstractBean,
        status: Int, ping: Int, error: String?,
        read: (Long) -> ProxyEntity?,
        write: (Long, Long, Int, Int, String?) -> Int,
    ): Boolean {
        val latest = read(profileId)
        return latest != null && latest.groupId == groupId &&
            latest.type == type && latest.requireBean() == testedBean &&
            write(profileId, groupId, status, ping, error) > 0
    }
}
