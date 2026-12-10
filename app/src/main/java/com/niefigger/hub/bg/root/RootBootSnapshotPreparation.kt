package com.niefigger.hub.bg.root

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.niefigger.hub.bg.root.RootDaemon.Mode
import com.niefigger.hub.bg.root.RootInterfacePolicy.interfaceSelector
import com.niefigger.hub.database.DataStore

/** Prepare boot-only policy and templates without publishing files or changing runtime state. */
internal fun RootDaemon.prepareRootBootPolicy(
    managed: Boolean, mode: Mode, ipv6: Boolean,
    internalInterfaces: Set<String>, ignoredInterfaces: () -> List<String>,
): String? {
    return if (managed) buildString {
        appendLine("mode ${mode.wire}")
        appendLine("ipv6 ${if (ipv6) 1 else 0}")
        appendLine("block6 ${if (!ipv6 && DataStore.rootDisableSystemIpv6) 1 else 0}")
        val selectors = tetherSelectors() + if (DataStore.tetherWifi) listOf("swlan+", "wifi+") else emptyList()
        (selectors + if (mode == Mode.TUN) configuredTunInterfaces() else emptyList())
            .filter { interfaceSelector.matches(it) && it.removeSuffix("+") !in internalInterfaces }
            .distinct().forEach { appendLine("select $it") }
        ignoredInterfaces().forEach { appendLine("ignore $it") }
    } else null
}

internal data class RootBootTemplates(val core: String?, val daemon: JsonObject?)

internal fun prepareRootBootTemplates(
    managed: Boolean, mode: Mode, bundled: Boolean, bootCore: String,
    bootDaemon: JsonObject, gatewayDnsPort: Int?, gson: Gson,
    withLogFile: (String) -> String, managedTunInbound: (JsonObject) -> JsonObject?,
): RootBootTemplates {
    // Marker strings are inserted structurally and replaced only by
    // validated kernel-derived values by the boot monitor.
    val templateCore = if (managed && mode == Mode.TUN && bundled) {
        val json = com.google.gson.JsonParser.parseString(withLogFile(bootCore)).asJsonObject
        managedTunInbound(json)?.let { inbound ->
            inbound.add("include_interface", strings(listOf("lo", "__NF_BOOT_IFACES__")))
            val old = inbound.get("route_exclude_address")?.let {
                if (it.isJsonArray) it.asJsonArray.map { item -> item.asString } else listOf(it.asString)
            }.orEmpty()
            inbound.add("route_exclude_address", strings(old + "__NF_BOOT_LOCAL__"))
            gson.toJson(json)
        }
    } else null
    val templateDaemon = if (templateCore != null || gatewayDnsPort != null) bootDaemon.deepCopy().apply {
        addProperty("coreConfigPath", RootBoot.runtimeBootCorePath)
        getAsJsonObject("network").add("hotspotInterfaces", strings(listOf("__NF_BOOT_IFACES__")))
    } else null
    return RootBootTemplates(templateCore, templateDaemon)
}

private fun strings(list: List<String>) = JsonArray().also { a -> list.forEach { a.add(it) } }
