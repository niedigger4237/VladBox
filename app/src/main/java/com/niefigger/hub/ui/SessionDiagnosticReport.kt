package com.niefigger.hub.ui

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.niefigger.hub.bg.core.SessionDiagnostics

/** Share only a bounded, sanitized local snapshot; never serialize presentation metadata. */
internal object SessionDiagnosticReport {
    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun canShare(presentation: SessionDiagnosticPresentation?, busy: Boolean): Boolean =
        !busy && presentation != null && !presentation.stale && presentation.snapshot != null

    fun build(presentation: SessionDiagnosticPresentation?, busy: Boolean): String? {
        if (!canShare(presentation, busy)) return null
        val snapshot = presentation?.snapshot ?: return null
        // Reuse the existing native diagnostic allowlist and bounds at the
        // export boundary. Decode also rejects inconsistent result/item pairs.
        val sanitized = SessionDiagnostics.decode(SessionDiagnostics.encode(snapshot))
        val report = JsonObject().apply {
            addProperty("schema_version", 1)
            addProperty("scope", "local_session_diagnostics_only")
            addProperty("internet_access_verified", false)
            add("snapshot", JsonParser.parseString(SessionDiagnostics.encode(sanitized)))
        }
        return gson.toJson(report)
    }
}
