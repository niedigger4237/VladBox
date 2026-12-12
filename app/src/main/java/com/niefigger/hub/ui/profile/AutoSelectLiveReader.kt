package com.niefigger.hub.ui.profile

import com.niefigger.hub.aidl.IHubService
import com.niefigger.hub.bg.proto.AutoSelectStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Session and definition fences on both sides of a read-only API request. */
internal object AutoSelectLiveReader {
    suspend fun read(binder: IHubService, identity: AutoSelectLiveIdentity): AutoSelectLiveFrame? =
        withTimeoutOrNull(4500L) {
            val session = withContext(Dispatchers.IO) { binder.selectorSessionId }
            if (session == 0L) return@withTimeoutOrNull null
            val tag = withContext(Dispatchers.IO) {
                identity.groupTag(binder.getDashboardProfiles(session))
            } ?: return@withTimeoutOrNull null
            val snapshot = AutoSelectStatus.read(tag)
            val confirmed = withContext(Dispatchers.IO) {
                binder.selectorSessionId == session &&
                    identity.groupTag(binder.getDashboardProfiles(session)) == tag &&
                    binder.selectorSessionId == session
            }
            currentCoroutineContext().ensureActive()
            if (confirmed) identity.project(snapshot) else null
        }
}
