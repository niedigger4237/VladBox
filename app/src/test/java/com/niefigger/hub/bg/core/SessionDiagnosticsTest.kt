package com.niefigger.hub.bg.core

import org.junit.Assert.*
import org.junit.Test

class SessionDiagnosticsTest {
    @Test
    fun samplesOnlyExactConfiguredKindsAndNeverDisclosesConfig() {
        val config = """{"outbounds":[{"type":"masque","tag":"secret-m","private_key":"private-material"},
          {"type":"selector","tag":"other"},{"type":"masque","tag":"secret-m"}],
          "endpoints":[{"type":"wireguard","tag":"secret-w","server":"private-address"},
          {"type":"other","tag":"ignored"}]}"""
        val seen = mutableListOf<String>()
        val snapshot = SessionDiagnostics.collect(config,
            { seen.add(it); SessionDiagnosticItem("wrong-kind", "session_published", 3, 2) },
            { seen.add(it); SessionDiagnosticItem("wireguard", "sampled", transportReady = true,
                deviceState = "up", peers = 4, established = 3, none = 1) })
        assertEquals(listOf("secret-m", "secret-w"), seen)
        assertEquals("sampled", snapshot.result)
        assertEquals(2, snapshot.items.size)
        assertEquals("masque", snapshot.items.first().kind)
        val encoded = SessionDiagnostics.encode(snapshot)
        for (secret in listOf("secret-m", "secret-w", "private-material", "private-address", "wrong-kind"))
            assertFalse(encoded.contains(secret))
        assertEquals(snapshot, SessionDiagnostics.decode(encoded))
    }

    @Test
    fun boundsNativeSamplesAndReportsTruncation() {
        val endpoints = (0..29).joinToString(",") { """{"type":"wireguard","tag":"peer-$it"}""" }
        val config = """{"endpoints":[$endpoints]}"""
        var calls = 0
        val snapshot = SessionDiagnostics.collect(config, { error("unexpected MASQUE") },
            { calls++; SessionDiagnosticItem("wireguard", "sampled") })
        assertEquals(SessionDiagnostics.MAX_ITEMS_PER_KIND, calls)
        assertEquals(SessionDiagnostics.MAX_ITEMS_PER_KIND, snapshot.items.size)
        assertTrue(snapshot.truncated)
        assertEquals(snapshot, SessionDiagnostics.decode(SessionDiagnostics.encode(snapshot)))
    }

    @Test
    fun capDoesNotStarveTheOtherProtocol() {
        val outbounds = (0..19).joinToString(",") { """{"type":"masque","tag":"m-$it"}""" }
        val config = """{"outbounds":[$outbounds],"endpoints":[{"type":"wireguard","tag":"w"}]}"""
        val snapshot = SessionDiagnostics.collect(config,
            { SessionDiagnosticItem("masque", "no_session") },
            { SessionDiagnosticItem("wireguard", "sampled") })
        assertTrue(snapshot.truncated)
        assertEquals(SessionDiagnostics.MAX_ITEMS_PER_KIND + 1, snapshot.items.size)
        assertEquals("wireguard", snapshot.items.last().kind)
    }

    @Test
    fun malformedOrUnsupportedConfigDoesNotCallProviders() {
        val unexpected: (String) -> SessionDiagnosticItem = { error("unexpected native sample") }
        for (config in listOf("not JSON", "[]", """{"outbounds":[],"endpoints":{}}"""))
            assertEquals("invalid_config", SessionDiagnostics.collect(config, unexpected, unexpected).result)
        assertEquals("no_targets", SessionDiagnostics.collect("""{"outbounds":[{"type":"selector","tag":"a"}]}""",
            unexpected, unexpected).result)
        assertEquals(SessionDiagnostics.unavailable(), SessionDiagnostics.decode("not JSON"))
        assertEquals(SessionDiagnostics.unavailable(), SessionDiagnostics.decode(
            """{"result":"unavailable","items":[{}],"truncated":false}"""))
    }

    @Test
    fun errorsAndUnexpectedProviderFieldsAreRedacted() {
        val config = """{"outbounds":[{"type":"masque","tag":"a"}],"endpoints":[{"type":"wireguard","tag":"b"}]}"""
        val snapshot = SessionDiagnostics.collect(config,
            { throw IllegalStateException("private error text") },
            { SessionDiagnosticItem("wireguard", "private-state", 9, -4,
                deviceState = "hidden-device", peers = -1, established = -3) })
        assertEquals(listOf("unknown", "unknown"), snapshot.items.map { it.state })
        assertEquals("unknown", snapshot.items.last().deviceState)
        assertEquals(0L, snapshot.items.last().peers)
        assertEquals(0L, snapshot.items.last().established)
        val encoded = SessionDiagnostics.encode(snapshot)
        assertFalse(encoded.contains("private"))
        assertFalse(encoded.contains("hidden"))
        assertEquals(snapshot, SessionDiagnostics.decode(encoded))
    }

    @Test
    fun emptyStatusesRoundTripWithoutProtocolData() {
        for (result in listOf("unavailable", "root_unsupported", "invalid_config", "no_targets")) {
            val snapshot = SessionDiagnosticSnapshot(result)
            assertEquals(snapshot, SessionDiagnostics.decode(SessionDiagnostics.encode(snapshot)))
        }
    }
}
