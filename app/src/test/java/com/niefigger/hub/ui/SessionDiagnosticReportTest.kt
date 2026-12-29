package com.niefigger.hub.ui

import com.google.gson.JsonParser
import com.niefigger.hub.bg.core.SessionDiagnosticItem
import com.niefigger.hub.bg.core.SessionDiagnosticSnapshot
import com.niefigger.hub.bg.core.SessionDiagnostics
import org.junit.Assert.*
import org.junit.Test

class SessionDiagnosticReportTest {
    private val sample = SessionDiagnosticSnapshot(
        "sampled",
        listOf(
            SessionDiagnosticItem("masque", "session_published", 3, 0),
            SessionDiagnosticItem("wireguard", "sampled", transportReady = true,
                deviceState = "up", peers = 2, established = 1, none = 1),
        ),
    )

    @Test
    fun sharesOnlyVersionedAllowlistedLocalSnapshot() {
        val observed = SessionDiagnosticObservation(987654321L, 123456789L, sample)
        val presentation = observed.forSession(987654321L)
        assertTrue(SessionDiagnosticReport.canShare(presentation, false))
        val report = requireNotNull(SessionDiagnosticReport.build(presentation, false))
        val root = JsonParser.parseString(report).asJsonObject
        assertEquals(setOf("schema_version", "scope", "internet_access_verified", "snapshot"), root.keySet())
        assertEquals(1, root.get("schema_version").asInt)
        assertEquals("local_session_diagnostics_only", root.get("scope").asString)
        assertFalse(root.get("internet_access_verified").asBoolean)
        assertEquals(sample, SessionDiagnostics.decode(root.getAsJsonObject("snapshot").toString()))
        assertFalse(report.contains("987654321"))
        assertFalse(report.contains("123456789"))
    }

    @Test
    fun refusesStaleBusyAndMissingObservations() {
        val observed = SessionDiagnosticObservation(9L, 123L, sample)
        val candidates = listOf(
            observed.forSession(0L) to false,
            observed.forSession(10L) to false,
            observed.forSession(9L) to true,
            SessionDiagnosticPresentation() to false,
            SessionDiagnosticPresentation(sample, 123L, stale = true) to false,
            null to false,
        )
        for ((value, busy) in candidates) {
            assertFalse(SessionDiagnosticReport.canShare(value, busy))
            assertNull(SessionDiagnosticReport.build(value, busy))
        }
    }

    @Test
    fun sanitizesUntrustedLabelsAndDropsUnknownKinds() {
        val input = SessionDiagnosticSnapshot("sampled", listOf(
            SessionDiagnosticItem("masque", "private-state-marker", 99, -1),
            SessionDiagnosticItem("wireguard", "sampled", deviceState = "private-device-marker", peers = -7),
            SessionDiagnosticItem("private-kind-marker", "sampled"),
        ))
        val text = requireNotNull(SessionDiagnosticReport.build(SessionDiagnosticPresentation(input), false))
        for (marker in listOf("private-state-marker", "private-device-marker", "private-kind-marker")) {
            assertFalse(text.contains(marker))
        }
        val parsed = JsonParser.parseString(text).asJsonObject.getAsJsonObject("snapshot")
        val restored = SessionDiagnostics.decode(parsed.toString())
        assertEquals(2, restored.items.size)
        assertEquals("unknown", restored.items[0].state)
        assertEquals(0, restored.items[0].httpMajor)
        assertEquals(0, restored.items[0].failures)
        assertEquals("unknown", restored.items[1].deviceState)
        assertEquals(0L, restored.items[1].peers)
    }

    @Test
    fun preservesUsefulUnavailableReasonsWithoutItems() {
        for (reason in listOf("unavailable", "root_unsupported", "no_targets", "invalid_config")) {
            val snapshot = SessionDiagnosticSnapshot(reason)
            val text = requireNotNull(SessionDiagnosticReport.build(SessionDiagnosticPresentation(snapshot), false))
            val parsed = JsonParser.parseString(text).asJsonObject.getAsJsonObject("snapshot")
            assertEquals(snapshot, SessionDiagnostics.decode(parsed.toString()))
        }
    }

    @Test
    fun inconsistentOrUnknownResultFailsClosed() {
        for (input in listOf(
            SessionDiagnosticSnapshot("root_unsupported", sample.items),
            SessionDiagnosticSnapshot("private-result-marker", sample.items),
            SessionDiagnosticSnapshot("sampled"),
        )) {
            val text = requireNotNull(SessionDiagnosticReport.build(SessionDiagnosticPresentation(input), false))
            assertFalse(text.contains("private-result-marker"))
            val parsed = JsonParser.parseString(text).asJsonObject.getAsJsonObject("snapshot")
            assertEquals(SessionDiagnostics.unavailable(), SessionDiagnostics.decode(parsed.toString()))
        }
    }

    @Test
    fun capsReportAndRetainsTruncation() {
        val input = SessionDiagnosticSnapshot("sampled",
            List(100) { SessionDiagnosticItem("wireguard", "sampled", peers = Long.MAX_VALUE) })
        val text = requireNotNull(SessionDiagnosticReport.build(SessionDiagnosticPresentation(input), false))
        val parsed = JsonParser.parseString(text).asJsonObject.getAsJsonObject("snapshot")
        val restored = SessionDiagnostics.decode(parsed.toString())
        assertEquals(SessionDiagnostics.MAX_ITEMS, restored.items.size)
        assertTrue(restored.truncated)
        assertTrue(text.length < 24_576)
    }
}
