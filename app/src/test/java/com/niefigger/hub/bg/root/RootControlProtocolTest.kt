package com.niefigger.hub.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootControlProtocolTest {
    @Test fun decodesMatchingVersionAndRequest() {
        val result = parseRootControlResult("""{"protocolVersion":2,"requestId":"status","result":{"code":"ok","snapshot":{"phase":"running"}}}""", "status")
        assertEquals("ok", result?.get("code")?.asString)
        assertEquals("running", result?.getAsJsonObject("snapshot")?.get("phase")?.asString)
    }

    @Test fun rejectsUnsupportedOrNonIntegerVersions() {
        for (version in listOf("1", "3", "\"2\"", "2.0", "2e0", "null", "true", "{}")) {
            val raw = """{"protocolVersion":$version,"requestId":"status","result":{}}"""
            assertNull(version, parseRootControlResult(raw, "status"))
        }
    }

    @Test fun rejectsWrongRequestAndMissingFields() {
        assertNull(parseRootControlResult("""{"protocolVersion":2,"requestId":"shutdown","result":{}}""", "status"))
        assertNull(parseRootControlResult("""{"protocolVersion":2,"result":{}}""", "status"))
        assertNull(parseRootControlResult("""{"requestId":"status","result":{}}""", "status"))
    }

    @Test fun rejectsMalformedOrNonObjectResults() {
        for (raw in listOf("", "{", "[]", "null",
            """{"protocolVersion":2,"requestId":"status"}""",
            """{"protocolVersion":2,"requestId":"status","result":null}""",
            """{"protocolVersion":2,"requestId":"status","result":[]}""")) {
            assertNull(raw, parseRootControlResult(raw, "status"))
        }
    }

    @Test fun preservesNativeResultWithoutInventingHealth() {
        val raw = """{"protocolVersion":2,"requestId":"status","result":{"code":"not_running","snapshot":null}}"""
        val result = parseRootControlResult(raw, "status")
        assertEquals("not_running", result?.get("code")?.asString)
        assertTrue(result?.get("snapshot")?.isJsonNull == true)
        assertEquals(RootHealth.ABSENT, RootHealth.parse(result, "asteriskbox"))
        assertEquals(RootHealth.UNKNOWN, RootHealth.parse(parseRootControlResult("{", "status"), "asteriskbox"))
    }

    @Test fun preservesHandoffAcknowledgementForExistingValidation() {
        val raw = """{"protocolVersion":2,"requestId":"shutdown-handoff","result":{"code":"ok","snapshot":{"owner":"asteriskbox","supervisorPid":42,"phase":"stopped"},"handoff":{"token":"test"}}}"""
        val result = parseRootControlResult(raw, "shutdown-handoff")
        assertEquals(42, result?.getAsJsonObject("snapshot")?.get("supervisorPid")?.asInt)
        assertEquals("test", result?.getAsJsonObject("handoff")?.get("token")?.asString)
        assertNull(parseRootControlResult(raw, "shutdown"))
    }
}
