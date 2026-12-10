package com.niefigger.hub.bg.root

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class RootConfigJsonTest {
    private val gson = GsonBuilder().serializeNulls().setPrettyPrinting().create()
    private val reserved = setOf("lo", "asterisk0", "hevtun0")

    @Test fun findsOnlyManagedTunInbound() {
        val document = JsonParser.parseString("""{"inbounds":[{"type":"socks","interface_name":"asterisk0"},{"type":"tun","interface_name":"other"},{"type":"tun","interface_name":"asterisk0","tag":"managed"}]}""").asJsonObject
        assertEquals("managed", findManagedRootTunInbound(document, "asterisk0")?.get("tag")?.asString)
        assertNull(findManagedRootTunInbound(document, "missing"))
        assertNull(findManagedRootTunInbound(JsonParser.parseString("{}").asJsonObject, "asterisk0"))
    }

    @Test fun readsArrayAndFiltersReservedInvalidAndDuplicateNames() {
        val json = """{"inbounds":[{"type":"tun","interface_name":"asterisk0","include_interface":["lo","asterisk0","hevtun0","ap0","usb0","ap0","wlan+","bad/name","abcdefghijklmnop"]}]}"""
        assertEquals(listOf("ap0", "usb0"), readRootTunInterfaces(json, "asterisk0", reserved))
    }

    @Test fun acceptsScalarAndIgnoresMissingOrObjectFields() {
        val prefix = """{"inbounds":[{"type":"tun","interface_name":"asterisk0","include_interface":"""
        assertEquals(listOf("ap0"), readRootTunInterfaces(prefix + "\"ap0\"}]}", "asterisk0", reserved))
        assertEquals(emptyList<String>(), readRootTunInterfaces(prefix + "{}}]}", "asterisk0", reserved))
        assertEquals(emptyList<String>(), readRootTunInterfaces("{}", "asterisk0", reserved))
        assertEquals(emptyList<String>(), readRootTunInterfaces("""{"inbounds":[{"type":"tun","interface_name":"other","include_interface":["ap0"]}]}""", "asterisk0", reserved))
    }

    @Test fun logRewritePreservesOtherFieldsAndSerializer() {
        val json = """{"log":{"level":"debug","output":"old","timestamp":false},"other":null}"""
        val expected = JsonParser.parseString("""{"log":{"level":"debug","output":"/private/sing-box.log","timestamp":true},"other":null}""").asJsonObject
        assertEquals(gson.toJson(expected), withRootLogFile(json, gson) { "/private/sing-box.log" })
    }

    @Test fun createsLogObjectWhenMissingOrNotAnObject() {
        for (input in listOf("{}", """{"log":false}""", """{"log":null}""")) {
            val result = JsonParser.parseString(withRootLogFile(input, gson) { "/private/log" }).asJsonObject
            assertEquals("/private/log", result.getAsJsonObject("log").get("output").asString)
            assertTrue(result.getAsJsonObject("log").get("timestamp").asBoolean)
        }
    }

    @Test fun logRewriteKeepsOriginalOnErrorAndResolvesPathAfterParse() {
        var pathReads = 0
        val invalid = "{"
        assertEquals(invalid, withRootLogFile(invalid, gson) { pathReads++; "/private/log" })
        assertEquals(0, pathReads)
        val valid = """{"log":{}}"""
        assertEquals(valid, withRootLogFile(valid, gson) { error("path unavailable") })
    }
}
