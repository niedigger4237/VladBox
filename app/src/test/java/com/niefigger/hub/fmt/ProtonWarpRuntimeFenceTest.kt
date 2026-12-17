package com.niefigger.hub.fmt

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class ProtonWarpRuntimeFenceTest {
    private fun json(s: String) = JsonParser.parseString(s).asJsonObject
    private val inner = """{"type":"wireguard","tag":"proxy","detour":"outer"}"""
    private fun fixture(awg: Boolean): Pair<JsonObject, ProtonWarpRuntimeFence.Chain> {
        val outer = if (awg) """{"type":"wireguard","tag":"outer","amnezia":{}}"""
            else """{"type":"masque","tag":"outer"}"""
        val config = json("""{"endpoints":[$inner${if (awg) ",$outer" else ""}],
            "outbounds":[{"type":"direct","tag":"direct"}${if (awg) "" else ",$outer"}],
            "route":{"final":"proxy","rules":[{"outbound":"direct"}]},
            "dns":{"servers":[{"tag":"dns-remote","detour":"proxy"},{"tag":"dns-direct"}]}}""")
        return config to ProtonWarpRuntimeFence.Chain("proxy", "outer", inner, outer, awg)
    }

    @Test fun preservesBothTransportsAndIntentionalDirectRules() {
        for (awg in listOf(false, true)) {
            val (config, chain) = fixture(awg)
            ProtonWarpRuntimeFence.check(config, listOf(chain))
            config.getAsJsonObject("route").addProperty("final", "direct")
            ProtonWarpRuntimeFence.check(config, listOf(chain))
        }
    }

    @Test fun rejectsChangedNodesAndPrivateOuterReferences() {
        val mutations = listOf<(JsonObject) -> Unit>(
            { it.getAsJsonArray("endpoints")[0].asJsonObject.addProperty("detour", "direct") },
            { it.getAsJsonArray("endpoints")[0].asJsonObject.addProperty("system", true) },
            { it.getAsJsonArray("endpoints").remove(0) },
            { it.getAsJsonObject("route").addProperty("final", "outer") },
            { it.getAsJsonObject("route").getAsJsonArray("rules").add(json("""{"rules":[{"outbound":"outer"}]}""")) },
            { it.getAsJsonObject("dns").getAsJsonArray("servers")[0].asJsonObject.addProperty("detour", "outer") },
            { it.getAsJsonArray("outbounds").add(json("""{"tag":"other","type":"selector","outbounds":["outer"]}""")) },
            { it.getAsJsonArray("outbounds").add(json("""{"tag":"other","type":"socks","detour":"outer"}""")) }
        )
        for (awg in listOf(false, true)) for (mutate in mutations) {
            val (config, chain) = fixture(awg)
            mutate(config)
            assertTrue(runCatching { ProtonWarpRuntimeFence.check(config, listOf(chain)) }.isFailure)
        }
    }
}
