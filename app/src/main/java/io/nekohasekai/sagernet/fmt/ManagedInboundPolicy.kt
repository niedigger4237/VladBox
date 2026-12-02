package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonObject
import io.nekohasekai.sagernet.Key

/** Managed inbounds are also consumed by Android and the ROOT supervisor.
 * Validate their contract after all user JSON overrides have been merged.
 * Raw full-core configurations intentionally bypass this policy.
 */
internal object ManagedInboundPolicy {
    data class Plan(
        val vpn: Boolean, val rootTun: Boolean, val tproxy: Boolean, val socksHelper: Boolean,
        val test: Boolean, val mixedPort: Int, val socksPort: Int, val tproxyPort: Int
    ) {
        val entryTags: List<String> get() = if (test) emptyList() else buildList {
            if (vpn || rootTun) add("tun-in")
            if (tproxy) add("tproxy-in")
            add(TAG_MIXED)
            if (socksHelper) add(TAG_SOCKS_HELPER)
        }
    }

    fun plan(mode: String, test: Boolean, mixed: Int, socks: Int, tproxy: Int): Plan {
        val known = setOf(Key.MODE_VPN, Key.MODE_PROXY, Key.MODE_ROOT_TUN,
            Key.MODE_ROOT_TPROXY, Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS)
        require(mode in known) { "Unknown service mode" }
        val p = Plan(mode == Key.MODE_VPN, !test && mode == Key.MODE_ROOT_TUN,
            !test && mode == Key.MODE_ROOT_TPROXY,
            !test && mode in setOf(Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS),
            test, mixed, socks, tproxy)
        if (!test) {
            val ports = buildList {
                add(mixed)
                if (p.tproxy) add(tproxy)
                if (p.socksHelper) add(socks)
            }
            require(ports.all { it in 1..65535 }) { "Managed inbound port must be between 1 and 65535" }
            require(ports.distinct().size == ports.size) { "Managed inbound ports conflict" }
        }
        return p
    }

    fun validate(json: JsonObject, plan: Plan, rootDevice: String) {
        if (plan.test) return
        val array = json.getAsJsonArray("inbounds") ?: error("Missing managed inbounds")
        val nodes = array.map { require(it.isJsonObject) { "Invalid inbound" }; it.asJsonObject }
        fun text(node: JsonObject, key: String): String? =
            node.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        fun port(node: JsonObject): Int? =
            node.get("listen_port")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asString?.toIntOrNull()
        fun flag(node: JsonObject, key: String): Boolean =
            node.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true
        fun required(tag: String, type: String): JsonObject {
            val matches = nodes.filter { text(it, "tag") == tag }
            require(matches.size == 1 && text(matches.single(), "type") == type) {
                "Managed inbound $tag must be a single $type inbound; check Custom JSON"
            }
            return matches.single()
        }
        fun requirePort(tag: String, type: String, expected: Int): JsonObject =
            required(tag, type).also {
                require(port(it) == expected) { "Managed inbound $tag port must match app settings ($expected)" }
            }
        requirePort(TAG_MIXED, "mixed", plan.mixedPort)
        if (plan.tproxy) requirePort("tproxy-in", "tproxy", plan.tproxyPort).also {
            require(text(it, "listen") == "::") { "ROOT MIXED requires its transparent listener on ::" }
        }
        if (plan.socksHelper) requirePort(TAG_SOCKS_HELPER, "socks", plan.socksPort).also {
            require(text(it, "listen") == "127.0.0.1") { "ROOT helper SOCKS must listen on loopback" }
            require(it.get("users")?.let { users -> users.isJsonArray && users.asJsonArray.size() == 0 } != false) {
                "ROOT helper SOCKS does not support authentication"
            }
        }
        if (plan.vpn || plan.rootTun) {
            val tun = required("tun-in", "tun")
            if (plan.rootTun) {
                require(text(tun, "interface_name") == rootDevice && flag(tun, "auto_route") && flag(tun, "auto_redirect")) {
                    "ROOT TUN requires the managed interface and automatic routing"
                }
            }
        }
        // Do not allow other inbounds to impersonate an inactive managed entry.
        val inactive = setOf("tun-in", "tproxy-in", TAG_SOCKS_HELPER) - plan.entryTags.toSet()
        require(nodes.none { text(it, "tag") in inactive }) { "Unexpected managed inbound for selected service mode" }
    }

    /** Check the actual staged pair, after native helper options have been
     * generated. Settings may change between core and daemon generation. */
    fun validateRootDelivery(core: JsonObject, daemon: JsonObject, mode: String) {
        require(daemon.get("mode")?.asString == mode) { "ROOT supervisor mode mismatch" }
        val (tag, section, field) = when (mode) {
            "tproxy" -> Triple("tproxy-in", "modeOptions", "transparentPort")
            "tun2socks", "bpf2socks" -> Triple(TAG_SOCKS_HELPER, "helper", "socksPort")
            "tun" -> return
            else -> error("Unknown ROOT mode")
        }
        val inbound = core.getAsJsonArray("inbounds")?.filter {
            it.isJsonObject && it.asJsonObject.get("tag")?.asString == tag
        }?.singleOrNull()?.asJsonObject ?: error("Missing managed ROOT inbound $tag")
        fun port(value: com.google.gson.JsonElement?): Int? =
            value?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asString?.toIntOrNull()?.takeIf { it in 1..65535 }
        val corePort = port(inbound.get("listen_port"))
        val daemonPort = port(daemon.get(section)?.takeIf { it.isJsonObject }?.asJsonObject?.get(field))
        require(corePort != null && corePort == daemonPort) {
            "ROOT helper port differs from generated $tag; reconnect after settings changes"
        }
    }
}
