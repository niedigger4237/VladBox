package com.niefigger.hub.ui.profile

import com.niefigger.hub.database.ProfileEditorPersistence
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.v2ray.StandardV2RayBean

/** In-memory editor session retained across configuration changes, never written to Bundle. */
internal class ProfileEditorSession(val profileId: Long) {
    val saveGate = ProfileEditorSaveGate()
    val chainState by lazy { ChainEditorState() }
    val wireGuardFiles by lazy { WireGuardFileEditState() }
    @Volatile var v2RayBean: StandardV2RayBean? = null
    var jsonRequest: ProfileJsonEditRequest? = null
    @Volatile var customConfigState: CustomConfigEditorState? = null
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
