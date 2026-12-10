package com.niefigger.hub.generator.warp

import org.junit.Assert.*
import org.junit.Test

class DpiStrategyArgumentsTest {
    @Test
    fun preservesNativeOffsetsModifiersAndEscapes() {
        assertEquals(
            listOf("-SZ", "-s1:5:2+sm", "--fake-offset=-1", "-A", "torst,ssl_err",
                "--fake-sni={sni}", "-Q", "r,o,m=-100", "--oob-data", "\\x20"),
            DpiStrategyArguments.tokenize(
                """-SZ -s1:5:2+sm --fake-offset=-1 -A "torst,ssl_err" --fake-sni={sni}
                    -Q r,o,m=-100 --oob-data '\x20'"""
            )
        )
        assertEquals(listOf("-e", " "), DpiStrategyArguments.tokenize("-e \" \""))
        assertEquals(24, DpiStrategyArguments.tokenize(List(24) { "-s1" }.joinToString(" ")).size)
    }

    @Test
    fun rejectsInvalidInputWithoutSilentlyDroppingTokens() {
        assertThrows(IllegalArgumentException::class.java) { DpiStrategyArguments.tokenize("-e '") }
        assertThrows(IllegalArgumentException::class.java) { DpiStrategyArguments.tokenize("-n пример") }
        assertThrows(IllegalArgumentException::class.java) { DpiStrategyArguments.tokenize("x".repeat(16385)) }
        assertEquals(listOf("-n", ""), DpiStrategyArguments.tokenize("-n \"\""))
    }

    @Test
    fun remembersOnlyTheSameEnabledCustomStrategy() {
        val item = DpiStrategyCatalog.Custom("custom-1", "Original", "-s1")
        val previous = DpiStrategyCatalog.Settings(custom = listOf(item))
        fun current(update: DpiStrategyCatalog.Custom) = previous.copy(custom = listOf(update))
        assertTrue(DpiStrategyCatalog.retainPreferred(item.id, previous, current(item.copy(name = "Renamed"))))
        assertFalse(DpiStrategyCatalog.retainPreferred(item.id, previous, current(item.copy(args = "-s2"))))
        assertFalse(DpiStrategyCatalog.retainPreferred(item.id, previous, current(item.copy(enabled = false))))
        assertFalse(DpiStrategyCatalog.retainPreferred(item.id, previous, previous.copy(custom = emptyList())))
        assertFalse(DpiStrategyCatalog.retainPreferred("manager-11", previous, previous.copy(disabled = setOf("manager-11"))))
    }
    @Test fun customTokensMatchNativeLimits() {
        assertEquals(listOf("-e", " "), DpiStrategyArguments.customTokens("-e \" \""))
        assertEquals(256, DpiStrategyArguments.customTokens(List(256) { "-s1" }.joinToString(" ")).size)
        for (raw in listOf("", "-n \"\"", List(257) { "-s1" }.joinToString(" "),
            "x".repeat(2049), List(8) { "x".repeat(2047) }.joinToString(" ") + "x")) {
            assertThrows(IllegalArgumentException::class.java) { DpiStrategyArguments.customTokens(raw) }
        }
    }

    @Test fun invalidCustomEntriesCannotShadowBundledStrategies() {
        val settings = DpiStrategyCatalog.Settings(custom = listOf(
            DpiStrategyCatalog.Custom("tlsrec", "Collision", "-s2"),
            DpiStrategyCatalog.Custom("custom-good", "First", "-s1"),
            DpiStrategyCatalog.Custom("custom-good", "Duplicate", "-s2"),
            DpiStrategyCatalog.Custom("custom-bad", "Invalid", "-n \"\""),
            DpiStrategyCatalog.Custom("custom-disabled", "Disabled", "-s1", false)
        ))
        val available = DpiStrategyCatalog.available(emptyList(), settings)
        assertEquals(DpiStrategyCatalog.strategies.size + 1, available.size)
        assertEquals(listOf("-s1"), available.single { it.id == "custom-good" }.arguments)
        assertEquals(listOf("--tlsrec", "1+s"), available.single { it.id == "tlsrec" }.arguments)
    }
    @Test fun rememberedIdRequiresExactArgumentsAndAnAvailableStrategy() {
        val strategy = DpiStrategySelector.Strategy("custom-test", listOf("-s1"))
        val fingerprint = DpiStrategyCatalog.fingerprint(strategy)
        assertEquals(64, fingerprint.length)
        assertEquals(strategy.id, DpiStrategyCatalog.preferred(strategy.id, fingerprint,
            listOf(strategy.copy(name = "Renamed"))))
        assertNull(DpiStrategyCatalog.preferred(strategy.id, fingerprint, listOf(strategy.copy(arguments = listOf("-s2")))))
        assertNull(DpiStrategyCatalog.preferred(strategy.id, fingerprint, emptyList()))
        assertNull(DpiStrategyCatalog.preferred(strategy.id, null, listOf(strategy)))
        assertFalse(DpiStrategyCatalog.retainPreferred(strategy.id,
            DpiStrategyCatalog.Settings(), DpiStrategyCatalog.Settings()))
    }
}
