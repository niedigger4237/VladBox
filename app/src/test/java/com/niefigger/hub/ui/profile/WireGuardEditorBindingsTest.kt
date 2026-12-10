package com.niefigger.hub.ui.profile

import org.junit.Assert.*
import org.junit.Test

class WireGuardEditorBindingsTest {
    @Test fun ownedEditorReadsAndWritesExactKeysAndValues() {
        val calls = mutableListOf<String>()
        val binding = WireGuardEditorBindings(
            { true }, { true },
            { calls.add("read:$it"); "fixture" },
            { calls.add("flag:$it"); true },
            { key, value -> calls.add("write:$key:$value") },
            { key, value -> calls.add("toggle:$key:$value") },
        )
        assertEquals("fixture", binding.read("awgH1"))
        assertTrue(binding.checked("awgEnabled"))
        binding.write("wgUdpMapping", "endpoint_independent")
        binding.toggle("awgEnabled", false)
        assertEquals(listOf("read:awgH1", "flag:awgEnabled",
            "write:wgUdpMapping:endpoint_independent", "toggle:awgEnabled:false"), calls)
    }

    @Test fun foreignEditorDoesNotReadSecretsOrWriteAnyFields() {
        val binding = WireGuardEditorBindings(
            { false }, { error("foreign admission") },
            { error("foreign text read") }, { error("foreign flag read") },
            { _, _ -> error("foreign text write") }, { _, _ -> error("foreign flag write") },
        )
        assertEquals("", binding.read("privateKey"))
        assertFalse(binding.checked("awgEnabled"))
        binding.write("privateKey", "fixture")
        binding.toggle("awgEnabled", true)
    }

    @Test fun mutationGateBlocksWritesButAllowsOwnedReads() {
        val binding = WireGuardEditorBindings(
            { true }, { false }, { "draft" }, { true },
            { _, _ -> error("blocked text write") }, { _, _ -> error("blocked flag write") },
        )
        assertEquals("draft", binding.read("name"))
        assertTrue(binding.checked("awgEnabled"))
        binding.write("name", "changed")
        binding.toggle("awgEnabled", false)
    }

    @Test fun eachCallbackRechecksOwnershipAndAdmission() {
        var owns = true
        var editable = true
        var writes = 0
        val binding = WireGuardEditorBindings(
            { owns }, { editable }, { "draft" }, { true }, { _, _ -> writes++ }, { _, _ -> writes++ },
        )
        binding.write("name", "first")
        editable = false
        binding.toggle("awgEnabled", true)
        editable = true
        owns = false
        binding.write("name", "foreign")
        assertEquals("", binding.read("name"))
        owns = true
        binding.toggle("awgEnabled", false)
        assertEquals(2, writes)
    }
}
