package com.niefigger.hub.generator.warp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DpiSettingsCodecTest {
    @Test fun preservesCustomStrategies() {
        val original = listOf(
            DpiStrategyCatalog.Custom("custom-1", "First", "--split 1+s"),
            DpiStrategyCatalog.Custom("custom-2", "Second", "--tlsrec 1+s", false)
        )
        assertEquals(original, DpiSettingsCodec.decodeCustom(JSONArray(DpiSettingsCodec.encodeCustom(original).toString())))
    }

    @Test fun skipsInvalidEntriesAndDefaultsEnabled() {
        val entries = JSONArray().put(JSONObject()).put("invalid")
            .put(JSONObject().put("id", " "))
            .put(JSONObject().put("id", "valid").put("args", "--split 1"))
        assertEquals(listOf(DpiStrategyCatalog.Custom("custom-valid", "", "--split 1")), DpiSettingsCodec.decodeCustom(entries))
        assertTrue(DpiSettingsCodec.decodeCustom(null).isEmpty())
    }
    @Test fun migratesLegacyIdsAndKeepsFirstDuplicate() {
        fun entry(id: String, args: String) = JSONObject().put("id", id).put("args", args)
        val decoded = DpiSettingsCodec.decodeCustom(JSONArray()
            .put(entry("tlsrec", "-s1"))
            .put(entry("custom-tlsrec", "-s2"))
            .put(entry("custom-unique", "-r1"))
            .put(entry("custom-invalid/id", "-s1")))
        assertEquals(listOf("custom-tlsrec", "custom-unique"), decoded.map { it.id })
        assertEquals("-s1", decoded.first().args)
        assertEquals(decoded, DpiSettingsCodec.decodeCustom(DpiSettingsCodec.encodeCustom(decoded)))
    }
}
