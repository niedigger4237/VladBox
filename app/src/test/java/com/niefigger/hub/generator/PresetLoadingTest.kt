package com.niefigger.hub.generator

import com.niefigger.hub.generator.proton.ProtonPresets
import com.niefigger.hub.generator.warp.WarpPresets
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PresetLoadingTest {
    private fun asset(name: String): String =
        requireNotNull(javaClass.classLoader.getResourceAsStream(name)).bufferedReader().use { it.readText() }

    @Test fun warpBasicSettingsDoNotReadAssets() {
        val reads = mutableListOf<String>()
        val presets = WarpPresets { reads += it; asset(it) }
        assertTrue(presets.dns.isNotEmpty())
        assertEquals(listOf("0.0.0.0/0", "::/0"), presets.allowedIps(true, false, emptySet()))
        assertTrue(reads.isEmpty())
        val first = presets.newSeed(Random(42))
        assertEquals(first, presets.newSeed(Random(42)))
        assertTrue(presets.siteNames.isNotEmpty())
        assertTrue(presets.clash.isNotEmpty())
        assertEquals(listOf("generator/warp_data.json"), reads)
    }

    @Test fun protonOnlyLoadsDomainsWhenNeeded() {
        val reads = mutableListOf<String>()
        val presets = ProtonPresets { reads += it; asset(it) }
        assertTrue(reads.isEmpty())
        val defaults = presets.defaults()
        presets.randomI1(defaults, Random(42))
        assertEquals(listOf("generator/proton_i1.json"), reads)
        val first = presets.randomWireSock(defaults, Random(42))
        assertEquals(first, presets.randomWireSock(defaults, Random(42)))
        assertEquals(listOf("generator/proton_i1.json", "generator/warp_data.json"), reads)
    }
    @Test fun warpCachesStaticPacketsAndRoutesWithoutChangingOutput() {
        val reads = mutableListOf<String>()
        val presets = WarpPresets { reads += it; asset(it) }
        val data = org.json.JSONObject(asset("generator/warp_data.json"))
        for (variant in com.niefigger.hub.config.wireguard.WarpConfExporter.Variant.entries) {
            if (variant == com.niefigger.hub.config.wireguard.WarpConfExporter.Variant.DOMAIN) continue
            val packets = presets.awgPackets(variant)
            val key = if (variant == com.niefigger.hub.config.wireguard.WarpConfExporter.Variant.QUIC) "quic" else "sip"
            val expected = data.getJSONObject("awgVariants").getString(key)
                .lineSequence().filter { it.contains('=') }
                .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
            assertEquals(expected, packets)
            assertSame(packets, presets.awgPackets(variant))
        }
        val sites = data.getJSONObject("sites")
        val selected = presets.siteNames.keys.toList().take(4).reversed().toSet()
        for (ipv6 in listOf(false, true)) {
            for (exclude in listOf(false, true)) {
                for (selection in listOf(emptySet(), selected, presets.siteNames.keys)) {
                    val raw = when {
                        exclude -> data.getString("nolan")
                        selection.isEmpty() -> "0.0.0.0/0, ::/0"
                        else -> presets.siteNames.keys.filter { it in selection }.joinToString(", ") { sites.getString(it) }
                    }
                    val expected = raw.split(',').map { it.trim() }
                        .filter { it.isNotEmpty() && (ipv6 || ':' !in it) }.distinct()
                    assertEquals(expected, presets.allowedIps(ipv6, exclude, selection))
                }
            }
            assertSame(presets.allowedIps(ipv6, true, emptySet()), presets.allowedIps(ipv6, true, selected))
            assertSame(presets.allowedIps(ipv6, false, emptySet()), presets.allowedIps(ipv6, false, emptySet()))
        }
        assertEquals(listOf("generator/warp_data.json"), reads)
    }
}
