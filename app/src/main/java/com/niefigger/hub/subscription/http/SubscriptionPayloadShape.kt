package com.niefigger.hub.subscription.http

import com.niefigger.hub.util.encoding.Base64Codec
import com.niefigger.hub.fmt.v2ray.XrayBalancerPlan
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Bounded, observation-only report. It is not an import-format decision. */
internal object SubscriptionPayloadShape {
    private const val MAX_CHARS = 262144
    private const val MAX_ENTRIES = 1024
    private val linkStart = Regex("(?i)^(?:vless|vmess|trojan|ss|ssr|hysteria2|hy2|tuic|socks5?|wireguard|awg|naive\\+https|ssh|anytls|sn)://")
    private val base64Chars = Regex("[A-Za-z0-9+/_=\\-]+")

    data class Shape(
        val format: String,
        val fullXray: Int = 0,
        val outbounds: Int = 0,
        val balancers: Int = 0,
        val leastPing: Int = 0,
        val observatory: Int = 0,
        val burstObservatory: Int = 0,
        val links: Int = 0,
        val resolvedLeastPing: Int = 0,
        val unresolvedBalancerConfigs: Int = 0,
        val leastLoad: Int = 0,
        val random: Int = 0,
        val roundRobin: Int = 0,
        val resolvedMembers: Int = 0,
    ) {
        fun summary(): String =
            "format=$format fullXray=$fullXray outbounds=$outbounds balancers=$balancers" +
                " leastPing=$leastPing observatory=$observatory burstObservatory=$burstObservatory links=$links" +
                " resolvedLeastPing=$resolvedLeastPing unresolvedBalancerConfigs=$unresolvedBalancerConfigs" +
                " leastLoad=$leastLoad random=$random roundRobin=$roundRobin resolvedMembers=$resolvedMembers"
    }

    fun inspect(body: String): Shape {
        if (body.length > MAX_CHARS) return Shape("oversize")
        val text = body.trim().removePrefix("\uFEFF").trim()
        inspectText(text, "")?.let { return it }
        val compact = text.filterNot { it.isWhitespace() }
        if (compact.isNotEmpty() && base64Chars.matches(compact)) {
            val decoded = runCatching { Base64Codec.decode(compact) }.getOrElse {
                runCatching { Base64Codec.decodeUrl(compact) }.getOrNull() ?: return Shape("unknown")
            }.toString(Charsets.UTF_8).trim().removePrefix("\uFEFF").trim()
            inspectText(decoded, "base64-")?.let { return it }
        }
        return Shape("unknown")
    }

    private fun inspectText(text: String, prefix: String): Shape? {
        if (text.startsWith("[Interface]", ignoreCase = true)) return Shape(prefix + "wireguard")
        if (text.startsWith("{") || text.startsWith("[")) {
            // Only inspect a shallow top-level document/array, never arbitrary nested trees.
            // Guard parser recursion on hostile input before calling JSONTokener.
            if (!boundedJson(text)) return Shape(prefix + "json-uninspected")
            val root = runCatching {
                val reader = JSONTokener(text)
                reader.nextValue().also { require(reader.nextClean() == '\u0000') }
            }.getOrNull() ?: return Shape(prefix + "invalid-json")
            val configs = when (root) {
                is JSONObject -> listOf(root)
                is JSONArray -> {
                    if (root.length() > MAX_ENTRIES) return Shape(prefix + "json-uninspected")
                    (0 until root.length()).mapNotNull { root.optJSONObject(it) }
                }
                else -> emptyList()
            }
            var full = 0
            var out = 0
            var bal = 0
            var least = 0
            var obs = 0
            var burst = 0
            var resolved = 0
            var unresolved = 0
            var load = 0
            var random = 0
            var roundRobin = 0
            var members = 0
            for (config in configs) {
                val outbounds = config.optJSONArray("outbounds")
                if (outbounds != null && config.optJSONArray("inbounds") != null) full++
                out += outbounds?.length() ?: 0
                if (config.optJSONObject("observatory") != null) obs++
                if (config.optJSONObject("burstObservatory") != null) burst++
                val groups = config.optJSONObject("routing")?.optJSONArray("balancers") ?: continue
                if (groups.length() > MAX_ENTRIES) return Shape(prefix + "json-uninspected")
                bal += groups.length()
                for (i in 0 until groups.length()) {
                    when (groups.optJSONObject(i)?.optJSONObject("strategy")?.optString("type")) {
                        "leastPing" -> least++
                        "leastLoad" -> load++
                        "random" -> random++
                        "roundRobin" -> roundRobin++
                    }
                }
                if (groups.length() > 0) {
                    val plan = runCatching { XrayBalancerPlan.parse(config) }.getOrNull()
                    if (plan == null) unresolved++ else {
                        resolved += plan.groups.count {
                            it.strategy == "leastPing" && it.memberIndices.isNotEmpty() &&
                                it.monitorCoverageComplete && it.ruleIndices.isNotEmpty()
                        }
                        members += plan.groups.filter { it.ruleIndices.isNotEmpty() &&
                            (it.strategy !in setOf("leastPing", "leastLoad") || it.monitorCoverageComplete) }
                            .sumOf { it.memberIndices.size }
                    }
                }
            }
            return Shape(prefix + "json", full, out, bal, least, obs, burst,
                resolvedLeastPing = resolved, unresolvedBalancerConfigs = unresolved,
                leastLoad = load, random = random, roundRobin = roundRobin, resolvedMembers = members)
        }
        val count = text.lineSequence().filter { linkStart.containsMatchIn(it.trimStart()) }.take(MAX_ENTRIES + 1).count()
        if (count > MAX_ENTRIES) return Shape(prefix + "links-uninspected")
        if (count > 0) return Shape(prefix + "links", links = count)
        if (text.contains("proxies:")) return Shape(prefix + "yaml")
        return null
    }

    private fun boundedJson(text: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (c in text) {
            if (quoted) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '\'', '/', '#' -> return false // reject lenient JSON comments/single quotes
                '{', '[' -> if (++depth > 48) return false
                '}', ']' -> if (--depth < 0) return false
            }
        }
        return !quoted && depth == 0
    }

    fun isLoopback(address: String): Boolean {
        val host = address.trim().removeSurrounding("[", "]")
        if (host.removeSuffix(".").equals("localhost", true)) return true
        // Only numeric IPv6 literals reach InetAddress. Never resolve subscription hostnames.
        if (':' in host) {
            if (host.length > 45 || !host.all { it in "0123456789abcdefABCDEF:." }) return false
            return try { java.net.InetAddress.getByName(host).isLoopbackAddress }
            catch (_: java.net.UnknownHostException) { false }
        }
        val parts = host.split('.')
        return parts.size == 4 && parts[0] == "127" && parts.all {
            it.isNotEmpty() && it.all { c -> c in '0'..'9' } && (it.toIntOrNull() ?: -1) in 0..255
        }
    }
}
