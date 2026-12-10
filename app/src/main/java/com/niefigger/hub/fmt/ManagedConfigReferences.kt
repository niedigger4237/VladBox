package com.niefigger.hub.fmt

import com.niefigger.hub.config.dns.BootstrapDnsPolicy
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Check references in the actual merged managed configuration, not only
 * the visual editor's fields. Managed DNS uses the typed server schema.
 * Leave rule semantics, SRS contents and runtime checks to sing-box.
 */
internal object ManagedConfigReferences {
    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    private fun JsonObject.obj(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject.objects(key: String): List<JsonObject> {
        val value = get(key) ?: return emptyList()
        if (value.isJsonNull) return emptyList()
        require(value.isJsonArray && value.asJsonArray.all { it.isJsonObject }) {
            "$key must be an array of objects"
        }
        return value.asJsonArray.map { it.asJsonObject }
    }
    private fun names(value: JsonElement?, path: String): List<String> {
        if (value == null || value.isJsonNull) return emptyList()
        val entries = if (value.isJsonArray) value.asJsonArray.toList() else listOf(value)
        require(entries.all { it.isJsonPrimitive && it.asJsonPrimitive.isString }) { "$path requires string tags" }
        return entries.map { it.asString }.filter { it.isNotBlank() }
    }
    private fun tags(nodes: List<JsonObject>, path: String): Set<String> {
        val list = nodes.mapNotNull { it.string("tag")?.takeIf(String::isNotBlank) }
        require(list.distinct().size == list.size) { "Duplicate tag in $path" }
        return list.toSet()
    }

    fun check(config: JsonObject) {
        val dns = config.obj("dns") ?: error("Missing managed DNS configuration")
        val route = config.obj("route") ?: error("Missing managed routing configuration")
        val servers = dns.objects("servers")
        val dnsTags = tags(servers, "dns.servers")
        val ruleSets = tags(route.objects("rule_set"), "route.rule_set")
        val outboundNodes = config.objects("outbounds") + config.objects("endpoints")
        val outboundTags = tags(outboundNodes, "outbounds/endpoints")
        fun reference(value: String?, allowed: Set<String>, path: String) {
            if (!value.isNullOrBlank()) require(value in allowed) { "$path references missing tag: $value" }
        }
        fun resolver(node: JsonObject, key: String, path: String): String? {
            val value = node.get(key) ?: return null
            if (value.isJsonNull) return null
            val tag = when {
                value.isJsonPrimitive && value.asJsonPrimitive.isString -> value.asString
                value.isJsonObject -> value.asJsonObject.string("server")
                else -> error("$path.$key requires a resolver tag or object")
            }
            require(!tag.isNullOrBlank()) { "$path.$key requires a DNS server" }
            reference(tag, dnsTags, "$path.$key")
            return tag
        }

        reference(dns.string("final"), dnsTags, "dns.final")
        reference(route.string("final"), outboundTags, "route.final")
        resolver(route, "default_domain_resolver", "route")
        val edges = mutableMapOf<String, String>()
        for ((i, server) in servers.withIndex()) {
            val path = "dns.servers[$i]"
            val target = resolver(server, "domain_resolver", path)
            val tag = server.string("tag")
            // The managed Remote DNS tag promises transport through the active
            // proxy. Custom JSON can add its own tags, but must not silently
            // turn this reserved server into a local or direct resolver.
            if (tag == "dns-remote") {
                require(server.string("type") in setOf("udp", "tcp", "tls", "https", "quic", "h3")) {
                    "$path: Remote DNS requires a network DNS transport"
                }
                require(server.string("detour") == "proxy") {
                    "$path: Remote DNS must use the managed proxy detour"
                }
            }
            if (tag == "dns-bootstrap") {
                require(server.string("type") in setOf("udp", "tcp", "tls", "https") &&
                    server.string("server")?.let(DnsServerAddress::literalIp) == true) {
                    "$path: Bootstrap DNS requires a literal IP and an independent network transport"
                }
                require(target == null && server.string("detour").isNullOrBlank()) {
                    "$path: Bootstrap DNS must not depend on another DNS resolver or proxy detour"
                }
                val tls = server.get("tls")
                if (tls != null && !tls.isJsonNull) {
                    require(tls.isJsonObject) { "$path.tls: expected TLS options" }
                    val insecure = tls.asJsonObject.get("insecure")
                    require(insecure == null || insecure.isJsonNull ||
                        insecure.isJsonPrimitive && insecure.asJsonPrimitive.isBoolean && !insecure.asBoolean) {
                        "$path: Bootstrap DNS requires TLS certificate verification"
                    }
                    val name = tls.asJsonObject.get("server_name")
                    require(name == null || name.isJsonNull ||
                        name.isJsonPrimitive && name.asJsonPrimitive.isString && BootstrapDnsPolicy.validTlsName(name.asString)) {
                        "$path: invalid Bootstrap DNS TLS server name"
                    }
                    if (server.string("type") in setOf("tls", "https")) {
                        val enabled = tls.asJsonObject.get("enabled")
                        require(enabled == null || enabled.isJsonNull ||
                            enabled.isJsonPrimitive && enabled.asJsonPrimitive.isBoolean && enabled.asBoolean) {
                            "$path: encrypted Bootstrap DNS cannot disable TLS"
                        }
                    }
                }
            }
            if (target != null && !tag.isNullOrBlank()) edges[tag] = target
            reference(server.string("detour"), outboundTags, "$path.detour")
        }
        // A resolver cannot resolve its own host, directly or through another server.
        for (start in edges.keys) {
            val visited = hashSetOf<String>()
            var current: String? = start
            while (current != null) {
                require(visited.add(current)) { "DNS resolver cycle involving $current" }
                current = edges[current]
            }
        }
        for ((i, node) in outboundNodes.withIndex()) resolver(node, "domain_resolver", "outbounds/endpoints[$i]")

        fun inspect(rule: JsonObject, path: String, dnsRule: Boolean) {
            names(rule.get("rule_set"), "$path.rule_set").forEach { reference(it, ruleSets, "$path.rule_set") }
            if (dnsRule) reference(rule.string("server"), dnsTags, "$path.server")
            else {
                val action = rule.string("action").orEmpty().ifEmpty { "route" }
                if (action in setOf("route", "route-options")) reference(rule.string("outbound"), outboundTags, "$path.outbound")
                if (action == "resolve") reference(rule.string("server"), dnsTags, "$path.server")
            }
            rule.objects("rules").forEachIndexed { i, child -> inspect(child, "$path.rules[$i]", dnsRule) }
        }
        dns.objects("rules").forEachIndexed { i, rule -> inspect(rule, "dns.rules[$i]", true) }
        route.objects("rules").forEachIndexed { i, rule -> inspect(rule, "route.rules[$i]", false) }
        config.objects("inbounds").forEachIndexed { i, node ->
            names(node.get("route_exclude_address_set"), "inbounds[$i].route_exclude_address_set")
                .forEach { reference(it, ruleSets, "inbounds[$i].route_exclude_address_set") }
            names(node.get("route_address_set"), "inbounds[$i].route_address_set")
                .forEach { reference(it, ruleSets, "inbounds[$i].route_address_set") }
        }
    }
}
