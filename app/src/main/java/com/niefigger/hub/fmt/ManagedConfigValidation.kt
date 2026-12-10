package com.niefigger.hub.fmt

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.niefigger.hub.IPv6Mode
import com.niefigger.hub.bg.TunAddressPlan

/** Validate the actual merged managed JSON in the original order, retaining purpose-specific gates. */
internal fun validateManagedConfig(
    json: String, forTest: Boolean, forExport: Boolean, inboundPlan: ManagedInboundPolicy.Plan,
    expectedDnsHijackHead: JsonArray, tunPlan: TunAddressPlan?, ipv6Mode: Int,
    onHijackChanged: () -> Unit, checkSrs: (JsonObject) -> Unit,
): JsonObject {
    if (!forTest && !forExport) {
        ManagedInboundPolicy.validate(com.google.gson.JsonParser.parseString(json).asJsonObject,
            inboundPlan, com.niefigger.hub.bg.root.RootDaemon.TUN_DEVICE)
    }
    // Validate the merged managed config, including global and per-profile JSON.
    // Raw full-core imports return earlier and remain entirely user-owned.
    val merged = com.google.gson.JsonParser.parseString(json).asJsonObject
    ManagedConfigReferences.check(merged)
    if (!forTest && !forExport && !DnsHijackPolicy.retainsGeneratedHead(merged, expectedDnsHijackHead)) {
        onHijackChanged()
    }
    ModernDnsValidation.check(merged)
    if (!forTest && !forExport) {
        checkSrs(merged)
    }
    if (tunPlan != null) {
        // A custom JSON override must not silently leave Android and the core on different subnets.
        val expected = if (ipv6Mode == IPv6Mode.DISABLE) listOf(tunPlan.cidr4)
            else listOf(tunPlan.cidr4, tunPlan.cidr6)
        val tun = com.google.gson.JsonParser.parseString(json).asJsonObject.getAsJsonArray("inbounds")
            ?.firstOrNull { it.isJsonObject && it.asJsonObject.get("tag")?.asString == "tun-in" }
            ?.asJsonObject
        val actual = tun?.get("address")
        require(actual?.isJsonArray == true && actual.asJsonArray.map { it.asString } == expected) {
            "Custom TUN address override conflicts with the managed VPN address plan; remove the override or use a raw config"
        }
    }
    return merged
}
