package com.niefigger.hub.ui

import com.niefigger.hub.bg.core.SessionDiagnosticSnapshot

/** Local presentation metadata. The session ID is never displayed or exported. */
internal data class SessionDiagnosticObservation(
    val sessionId: Long?,
    val checkedAtMillis: Long,
    val snapshot: SessionDiagnosticSnapshot,
) {
    fun forSession(activeSessionId: Long): SessionDiagnosticPresentation =
        if ((sessionId != null && sessionId != activeSessionId) ||
            (snapshot.result == "sampled" && (sessionId == null || sessionId <= 0L))) {
            // An old sample must not be rendered even if the old status looked healthy.
            SessionDiagnosticPresentation(stale = true)
        } else {
            SessionDiagnosticPresentation(snapshot = snapshot, checkedAtMillis = checkedAtMillis)
        }
}

internal data class SessionDiagnosticPresentation(
    val snapshot: SessionDiagnosticSnapshot? = null,
    val checkedAtMillis: Long? = null,
    val stale: Boolean = false,
)
