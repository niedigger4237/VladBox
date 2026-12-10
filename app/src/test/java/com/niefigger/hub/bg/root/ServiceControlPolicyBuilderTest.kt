package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

class ServiceControlPolicyBuilderTest {
    private fun policy(
        flags: Set<String> = emptySet(), text: Map<String, String> = emptyMap(),
        sdk: Int = 33, warnings: MutableList<String> = mutableListOf(),
    ) = ServiceControlPolicyBuilder.buildJson({ it in flags }, { text[it].orEmpty() }, sdk, { warnings.add(it) })

    private fun JsonObject.enabled() = get("enabled").asBoolean
    private fun JsonObject.wifi(name: String) = getAsJsonObject("wifi").getAsJsonObject(name)
    private fun JsonObject.starts() = ServiceControlPolicyBuilder.hasStartRule(this)

    @Test fun masterWithoutValidActionsDoesNotArmNativePolicy() {
        val empty = policy(setOf("scEnabled"))
        assertFalse(empty.enabled())
        assertFalse(empty.starts())
        assertEquals("""{"enabled":false,"schedule":{"enabled":false,"startCron":"","stopCron":""},"wifi":{"connectStart":{"enabled":false,"ssids":[],"bssids":[]},"connectStop":{"enabled":false,"ssids":[],"bssids":[]},"disconnectStart":{"enabled":false,"ssids":[],"bssids":[]},"disconnectStop":{"enabled":false,"ssids":[],"bssids":[]},"enabled":false},"keyguard":{"enabled":false,"lockStart":false,"lockStop":false,"unlockStart":false,"unlockStop":false}}""", empty.toString())
        assertFalse(policy(setOf("scWifi", "scWifi_connectStart", "scWifi_connectStart_any")).enabled())
    }

    @Test fun scheduleRequiresBothValidCronExpressions() {
        val flags = setOf("scEnabled", "scSchedule")
        val valid = policy(flags, mapOf("scStartCron" to " 0 8 * * 1-5 ", "scStopCron" to "0 20 * * *"))
        assertTrue(valid.enabled())
        assertTrue(valid.starts())
        assertEquals("0 8 * * 1-5", valid.getAsJsonObject("schedule").get("startCron").asString)
        val warnings = mutableListOf<String>()
        val invalid = policy(flags, mapOf("scStartCron" to "0 8 * * *", "scStopCron" to "60 20 * * *"), warnings = warnings)
        assertFalse(invalid.enabled())
        assertFalse(invalid.starts())
        assertEquals("", invalid.getAsJsonObject("schedule").get("startCron").asString)
        assertEquals("", invalid.getAsJsonObject("schedule").get("stopCron").asString)
        assertEquals(listOf("Service Control: disabled invalid cron schedule"), warnings)
    }

    @Test fun anyWifiExplicitlyAllowsEmptyIdentifiers() {
        val flags = setOf("scEnabled", "scWifi", "scWifi_connectStart", "scWifi_connectStart_any")
        val result = policy(flags, mapOf("scWifi_connectStart_bssids" to "invalid"))
        assertTrue(result.enabled())
        assertTrue(result.starts())
        assertTrue(result.wifi("connectStart").enabled())
        assertEquals(0, result.wifi("connectStart").getAsJsonArray("ssids").size())
        assertEquals(0, result.wifi("connectStart").getAsJsonArray("bssids").size())
    }

    @Test fun emptyOrInvalidSpecificWifiNeverBecomesAnyNetwork() {
        val flags = setOf("scEnabled", "scWifi", "scWifi_connectStart")
        for (input in listOf(emptyMap(), mapOf("scWifi_connectStart_ssids" to "Home", "scWifi_connectStart_bssids" to "invalid"))) {
            val warnings = mutableListOf<String>()
            val result = policy(flags, input, warnings = warnings)
            assertFalse(result.enabled())
            assertFalse(result.starts())
            assertEquals(listOf("Service Control: disabled incomplete or invalid Wi-Fi rule connectStart"), warnings)
        }
    }

    @Test fun specificWifiPreservesSsidOrderAndNormalizesBssidDuplicates() {
        val result = policy(setOf("scEnabled", "scWifi", "scWifi_disconnectStart"),
            mapOf("scWifi_disconnectStart_ssids" to "Home;Office,Home", "scWifi_disconnectStart_bssids" to "AA-BB-CC-DD-EE-FF,aabbccddeeff"))
        val rule = result.wifi("disconnectStart")
        assertTrue(rule.enabled())
        assertTrue(result.starts())
        assertEquals(listOf("Home", "Office"), rule.getAsJsonArray("ssids").map { it.asString })
        assertEquals(listOf("aa:bb:cc:dd:ee:ff"), rule.getAsJsonArray("bssids").map { it.asString })
    }

    @Test fun conflictingWifiStopWinsAndStopOnlyDoesNotAuthorizeWaiting() {
        for (prefix in listOf("connect", "disconnect")) {
            val start = "${prefix}Start"
            val stop = "${prefix}Stop"
            val result = policy(setOf("scEnabled", "scWifi", "scWifi_$start", "scWifi_${start}_any",
                "scWifi_$stop", "scWifi_${stop}_any"))
            assertFalse(result.wifi(start).enabled())
            assertTrue(result.wifi(stop).enabled())
            assertTrue(result.enabled())
            assertFalse(result.starts())
        }
    }

    @Test fun keyguardRequiresApi33AndStopWinsConflicts() {
        val flags = setOf("scEnabled", "scKeyguard", "scLockStart", "scLockStop", "scUnlockStart", "scUnlockStop")
        assertFalse(policy(flags, sdk = 32).enabled())
        val result = policy(flags)
        val keyguard = result.getAsJsonObject("keyguard")
        assertTrue(keyguard.enabled())
        assertFalse(keyguard.get("lockStart").asBoolean)
        assertTrue(keyguard.get("lockStop").asBoolean)
        assertFalse(keyguard.get("unlockStart").asBoolean)
        assertTrue(keyguard.get("unlockStop").asBoolean)
        assertFalse(result.starts())
        assertTrue(policy(setOf("scEnabled", "scKeyguard", "scUnlockStart")).starts())
    }

    @Test fun masterDisabledSuppressesAllEffectiveActions() {
        val result = policy(setOf("scSchedule", "scWifi", "scWifi_connectStart", "scWifi_connectStart_any",
            "scKeyguard", "scUnlockStart"), mapOf("scStartCron" to "0 8 * * *", "scStopCron" to "0 20 * * *"))
        assertFalse(result.enabled())
        assertFalse(result.starts())
        for (name in listOf("schedule", "wifi", "keyguard")) assertFalse(result.getAsJsonObject(name).enabled())
    }
}
