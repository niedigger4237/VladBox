package com.niefigger.hub.ui.profile

import com.niefigger.hub.database.ProfileEditorPersistence
import com.niefigger.hub.database.ProxyEntity

/** In-memory editor session retained across configuration changes, never written to Bundle. */
internal class ProfileEditorSession(val profileId: Long) {
    val saveGate = ProfileEditorSaveGate()
    val chainState by lazy { ChainEditorState() }
    @Volatile var ready = false
        private set
    @Volatile var baseline: ProfileEditorPersistence.Baseline? = null
        private set
    private var resolved = false
    private var row: ProxyEntity? = null

    @Synchronized
    fun resolve(read: (Long) -> ProxyEntity?): ProxyEntity? {
        if (!resolved) {
            val loaded = read(profileId)
            baseline = loaded?.let { ProfileEditorPersistence.Baseline(it) }
            row = loaded
            resolved = true
        }
        return row
    }

    fun markReady() {
        ready = true
    }

    fun canRestore(editorId: Long, cacheId: Long): Boolean =
        ready && profileId == editorId && profileId == cacheId && !saveGate.isClaimed
}
