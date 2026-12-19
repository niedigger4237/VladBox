package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.internal.MissingConnectivityProxy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AutoSelectValidationTest {
    private fun fixture() = XrayAutoSelectDefinitionTest().fixture()

    @Test fun persistedDataIsValidatedOnBothSidesOfTheColumn() {
        val bean = XrayAutoSelectDefinition.prepare(fixture()).single()
        val valid = bean.definition
        val bytes = KryoConverters.serialize(bean)
        val marker = "leastLoad".toByteArray()
        val start = bytes.indices.first { i -> bytes.copyOfRange(i, i + marker.size).contentEquals(marker) }
        bytes[start] = 'X'.code.toByte()
        assertThrows(IllegalArgumentException::class.java) { KryoConverters.autoSelectDeserialize(bytes) }
        fun reject(edit: (JSONObject) -> Unit) {
            bean.definition = JSONObject(valid).apply(edit).toString()
            val e = assertThrows(IllegalArgumentException::class.java) { KryoConverters.serialize(bean) }
            assertTrue(e.message == "Invalid or unsupported Auto Select definition" || e.message!!.startsWith("Auto Select validation stage=member "))
            assertFalse(e.message!!.contains("secret"))
            assertNull(e.cause)
        }
        reject { it.put("version", 2) }
        reject { it.put("fallbackPolicy", "direct") }
        reject { it.put("members", JSONArray()) }
        reject { it.remove("monitorSettings") }
        reject { it.put("observedTags", JSONArray()) }
        reject { it.put("outbounds", JSONArray()) }
        reject { it.getJSONArray("members").getJSONObject(0).put("tag", "proxy-2") }
        reject { it.getJSONArray("members").getJSONObject(0).put("protocol", "secret-uuid") }
        reject { it.getJSONArray("members").getJSONObject(0).put("proxySettings", JSONObject().put("tag", "proxy")) }
        reject { it.getJSONArray("members").getJSONObject(0).put("customOutboundJson", "") }
        reject { it.getJSONArray("members").getJSONObject(0).getJSONObject("streamSettings")
            .put("sockopt", JSONObject().put("dialerProxy", "direct")) }
        reject { it.getJSONArray("members").getJSONObject(0).getJSONObject("streamSettings").put("network", "unsupported") }
        reject { it.getJSONArray("members").getJSONObject(0).getJSONObject("streamSettings")
            .getJSONObject("realitySettings").put("shortId", "abc") }
        reject { it.getJSONArray("members").getJSONObject(0).getJSONObject("streamSettings")
            .getJSONObject("realitySettings").put("password", "secret") }
        reject { it.getJSONArray("members").getJSONObject(0).put("streamSettings",
            JSONObject("""{"security":"tls","tlsSettings":{"allowInsecure":true}}""")) }
        for (bad in listOf(valid + "{}", "{\"version\":1," + valid.drop(1), "[".repeat(1000) + "]".repeat(1000),
            " ".repeat(4 * 1024 * 1024 + 1))) {
            bean.definition = bad
            assertThrows(IllegalArgumentException::class.java) { AutoSelectValidator.validate(bean) }
        }
        bean.definition = valid
        bean.customConfigJson = """{"route":{"final":"direct"}}"""
        assertThrows(IllegalArgumentException::class.java) { AutoSelectValidator.validate(bean) }
    }

    @Test fun booleanTokensAreConsumedWithoutWeakeningStreamValidation() {
        AutoSelectValidator.checkJson("""{"enabled":true,"disabled":false,"values":[true,false]}""")
        for (bad in listOf("""{"enabled":tru}""", """{"enabled":false,"enabled":true}""", """{"enabled":true} false""")) {
            assertThrows(IllegalArgumentException::class.java) { AutoSelectValidator.checkJson(bad) }
        }
    }

    @Test fun strictStrategyAndMonitoring() {
        fun reject(edit: (JSONObject) -> Unit) {
            assertThrows(IllegalArgumentException::class.java) { XrayAutoSelectDefinition.prepare(fixture().apply(edit)) }
        }
        fun JSONObject.group() = getJSONObject("routing").getJSONArray("balancers").getJSONObject(0)
        reject { it.group().put("selector", JSONArray().put("missing")) }
        reject { it.group().put("unknown", false) }
        reject { it.remove("burstObservatory") }
        for ((key, value) in listOf("expected" to -1, "maxRTT" to "-1s", "tolerance" to 1.01,
            "baselines" to JSONArray().put("0s"), "unknown" to 0, "expected" to "1",
            "costs" to JSONArray("""[{"match":"(?=x)","regexp":true}]"""),
            "costs" to JSONArray("""[{"match":"[","regexp":true}]"""))) {
            reject { it.group().getJSONObject("strategy").getJSONObject("settings").put(key, value) }
        }
        for ((key, value) in listOf("timeout" to "25h", "interval" to "0s", "sampling" to 0,
            "sampling" to 1025, "httpMethod" to "POST", "destination" to "https://user:pass@host/",
            "parallelism" to 33, "enableConcurrency" to true)) {
            reject { it.getJSONObject("burstObservatory").getJSONObject("pingConfig").put(key, value) }
        }
        val input = fixture()
        val ping = input.getJSONObject("burstObservatory").getJSONObject("pingConfig")
        ping.put("connectivity", "https://check.invalid/")
        assertThrows(MissingConnectivityProxy::class.java) { XrayAutoSelectDefinition.prepare(input) }
        ping.put("connectivityOutbound", "direct")
        assertThrows(MissingConnectivityProxy::class.java) { XrayAutoSelectDefinition.prepare(input) }
    }
}
