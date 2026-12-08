package com.niefigger.hub.ui.profile

/** Bind editor actions to the owning Activity identity, not an unrelated cache selection. */
internal object ProfileEditorActionPolicy {
    fun ownsCache(editorId: Long, cacheId: Long): Boolean = editorId == cacheId

    /** A preflight only; the removal owner must still validate its transactional target. */
    fun matchesDeleteTarget(
        editorId: Long, cacheId: Long, confirmedId: Long, confirmedGroupId: Long,
        currentId: Long?, currentGroupId: Long?,
    ): Boolean = editorId != 0L && ownsCache(editorId, cacheId) &&
        confirmedId == editorId && currentId == confirmedId && currentGroupId == confirmedGroupId
}
