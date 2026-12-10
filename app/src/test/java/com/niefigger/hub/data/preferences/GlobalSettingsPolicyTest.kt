package com.niefigger.hub.data.preferences

import com.niefigger.hub.Key
import org.junit.Assert.*
import org.junit.Test

class GlobalSettingsPolicyTest {
    @Test fun missingValuesAreSeededInOriginalOrder() {
        val calls = mutableListOf<String>()
        GlobalSettingsPolicy.initGlobal(
            { calls.add("read:$it"); null },
            { calls.add("speed:$it") },
            { calls.add("readPort"); 10811 },
            { calls.add("port:$it") })
        assertEquals(listOf("read:${Key.SPEED_INTERVAL}", "speed:1000",
            "read:${Key.MIXED_PORT}", "readPort", "port:10811"), calls)
    }

    @Test fun existingRawStringsEvenInvalidOrEmptyAreNotOverwritten() {
        val calls = mutableListOf<String>()
        GlobalSettingsPolicy.initGlobal(
            { calls.add(it); if (it == Key.SPEED_INTERVAL) "" else "bad-port" },
            { error("unexpected speed write") },
            { error("unexpected mixed port read") },
            { error("unexpected port write") })
        assertEquals(listOf(Key.SPEED_INTERVAL, Key.MIXED_PORT), calls)
    }

    @Test fun eachMissingKeyIsInitializedIndependently() {
        val calls = mutableListOf<String>()
        GlobalSettingsPolicy.initGlobal(
            { if (it == Key.SPEED_INTERVAL) "2000" else null },
            { error("unexpected speed write") }, { 10808 }, { calls.add("port:$it") })
        assertEquals(listOf("port:10808"), calls)
        calls.clear()
        GlobalSettingsPolicy.initGlobal(
            { if (it == Key.MIXED_PORT) "9000" else null },
            { calls.add("speed:$it") }, { error("unexpected port read") }, { error("unexpected port write") })
        assertEquals(listOf("speed:1000"), calls)
    }

    @Test fun portReadPrecedesUserIndexEvenWhenStoredPortIsValid() {
        val calls = mutableListOf<String>()
        val result = GlobalSettingsPolicy.getLocalPort(Key.MIXED_PORT, 10808,
            { calls.add("read:$it"); "12345" }, { calls.add("user"); 7 })
        assertEquals(12345, result)
        assertEquals(listOf("read:${Key.MIXED_PORT}", "user"), calls)
    }

    @Test fun portFallbackAndBoundariesRemainUnchanged() {
        val key = Key.MIXED_PORT
        for (raw in listOf(null, "", "bad", "1024", "65536", "-1")) {
            assertEquals("raw=$raw", 10815, GlobalSettingsPolicy.getLocalPort(key, 10808, { raw }, { 7 }))
        }
        for (port in listOf(1025, 65535, 10808)) {
            assertEquals(port, GlobalSettingsPolicy.getLocalPort(key, 10808, { "$port" }, { 7 }))
        }
        // The historical parser returns its supplied fallback even if outside the port range.
        assertEquals(70000, GlobalSettingsPolicy.getLocalPort(key, 10808, { null }, { 59192 }))
    }

    @Test fun portWritesRawDecimalWithoutValidation() {
        val values = mutableListOf<Pair<String, String>>()
        for (port in listOf(10808, -1, 65536)) {
            GlobalSettingsPolicy.saveLocalPort(Key.MIXED_PORT, port) { key, value -> values.add(key to value) }
        }
        assertEquals(listOf(Key.MIXED_PORT to "10808", Key.MIXED_PORT to "-1",
            Key.MIXED_PORT to "65536"), values)
    }

    @Test fun failuresPropagateAndPreventLaterOperations() {
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching {
            GlobalSettingsPolicy.initGlobal(
                { if (it == Key.SPEED_INTERVAL) null else error("unexpected later read") },
                { throw failure }, { error("unexpected port read") }, { error("unexpected port write") })
        }.exceptionOrNull())
        assertSame(failure, runCatching {
            GlobalSettingsPolicy.getLocalPort(Key.MIXED_PORT, 10808, { throw failure },
                { error("unexpected user index") })
        }.exceptionOrNull())
    }
}
