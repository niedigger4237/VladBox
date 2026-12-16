package com.niefigger.hub.config.wireguard

import com.niefigger.hub.config.wireguard.proton.ProtonImport
import com.niefigger.hub.config.wireguard.proton.ProtonNetwork
import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.validation.ProtonAwgValidation
import org.json.JSONObject
import org.json.JSONArray
import java.util.Locale
import com.niefigger.hub.config.wireguard.validation.WarpConfigValidation
import com.niefigger.hub.config.wireguard.ProtonConfExporter as Conf

internal object ProtonStructuredExporter {
    private fun obj(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
        pairs.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
    }
    private fun arr(values: Collection<*>) = JSONArray(values)
    private fun quote(s: String) = JSONObject.quote(s)
    private fun yamlKey(s: String) = s.replace(Regex("([a-z])([A-Z])"), "$1-$2").lowercase(java.util.Locale.ROOT)
    private fun numeric(s: String): String {
        require(s.matches(Regex("[0-9]+(-[0-9]+)?"))) { "Invalid AWG parameter" }
        return s
    }

    fun clash(configs: List<ProtonParser.Config>, o: Conf.Options): Conf.Output =
        requireNotNull(clashBatch(configs.map { it.name to it }, o, null)) { "No valid Clash profiles" }

    private fun clashBatch(configs: List<Pair<String, ProtonParser.Config>>, o: Conf.Options,
                           errors: MutableList<String>?, checkCancelled: () -> Unit = {}): Conf.Output? {
        Conf.validate(o)
        val lines = mutableListOf("proxies:")
        // Proxy names must not collide with group names or built-in outbounds.
        val used = mutableSetOf("Proton", "Other", "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE")
            .map { it.lowercase(Locale.ROOT) }.toMutableSet()
        val proton = mutableListOf<String>()
        val other = mutableListOf<String>()
        val flags = mapOf("JP" to "🇯🇵", "US" to "🇺🇸", "NL" to "🇳🇱", "DE" to "🇩🇪", "FR" to "🇫🇷", "GB" to "🇬🇧", "CA" to "🇨🇦", "AU" to "🇦🇺", "RO" to "🇷🇴", "MX" to "🇲🇽", "NO" to "🇳🇴", "SG" to "🇸🇬", "CH" to "🇨🇭", "PL" to "🇵🇱")
        configs.forEach { (sourceName, p) ->
            checkCancelled()
            try {
            val profile = mutableListOf<String>()
            val base = p.name.replace(Regex("FREE#?"), "").trimEnd('-').ifBlank { "Proton" }
                .filterNot { it.isISOControl() }.take(128).ifBlank { "Proton" }
            val country = Regex("^([A-Z]{2})[-_]").find(base)?.groupValues?.get(1)
            val label = flags[country]?.let { "$it $base" } ?: base
            var name = label
            var n = 2
            while (name.lowercase(Locale.ROOT) in used) name = "$label ${n++}"
            profile += listOf("- name: ${quote(name)}", "  type: wireguard", "  server: ${quote(p.host)}", "  port: ${Conf.port(p, o)}")
            require(p.addresses.count { ':' !in it } <= 1 && p.addresses.count { ':' in it } <= 1) {
                "Clash supports only one interface address per IP family"
            }
            p.addresses.firstOrNull { ':' !in it }?.let { profile += "  ip: ${quote(it.substringBefore('/'))}" }
            p.addresses.firstOrNull { ':' in it }?.let { profile += "  ipv6: ${quote(it.substringBefore('/'))}" }
            profile += listOf("  private-key: ${quote(p.privateKey)}", "  public-key: ${quote(p.publicKey)}",
                "  allowed-ips: [${p.allowedIps.joinToString(", ", transform = ::quote)}]")
            p.presharedKey?.let { profile += "  pre-shared-key: ${quote(it)}" }
            Conf.keepalive(p, o)?.let { profile += "  persistent-keepalive: $it" }
            profile += listOf("  udp: true", "  mtu: ${Conf.mtu(p, o)}")
            if (p.dns.isNotEmpty()) {
                profile += listOf("  remote-dns-resolve: true", "  dns: [${p.dns.joinToString(", ", transform = ::quote)}]")
            }
            profile += listOf("  amnezia-wg-option:", "    version: 3")
            Conf.awg(p, o.copy(format = Conf.Format.CLASH)).forEach { (key, value) ->
                profile += "    $key: ${if ('-' in value) quote(value) else numeric(value)}"
            }
            Conf.signatures(p, o).forEachIndexed { i, v ->
                if (v.isNotBlank()) profile += "    i${i + 1}: ${quote(v)}"
            }
            if (o.awg3) WarpConfigValidation.ranges(o.ranges).forEach { (key, value) ->
                profile += "    ${yamlKey(key)}: ${numeric(value)}"
            }
            if (o.awg31) profile += "    disable-cookies: true"
            profile += ""
            // Publish only fully rendered profiles, with matching group membership.
            used.add(name.lowercase(Locale.ROOT))
            lines += profile
            if (Regex("(^|[_-])([A-Z]{2})([-_]FREE)?([#_-]|$)", RegexOption.IGNORE_CASE).containsMatchIn(p.name)) proton += name else other += name
            } catch (e: IllegalArgumentException) {
                if (errors == null) throw e
                errors += "${sourceLabel(sourceName)}: ${e.message ?: "Invalid configuration"}"
            }
        }
        checkCancelled()
        if (proton.isEmpty() && other.isEmpty()) return null
        lines += "proxy-groups:"
        fun group(name: String, members: List<String>) {
            if (members.isEmpty()) return
            lines += listOf("- name: $name", "  type: select", "  proxies:")
            members.forEach { lines += "    - ${quote(it)}" }
            lines += listOf("  url: 'http://speed.cloudflare.com/'", "  unified-delay: true", "  interval: 300")
        }
        group("Proton", proton)
        group("Other", other)
        return Conf.Output("clash-config.yaml", lines.joinToString("\n", postfix = "\n"))
    }

    fun xray(p: ProtonParser.Config, o: Conf.Options, index: Int): Conf.Output {
        Conf.validate(o)
        val a = Conf.awg(p, o.copy(format = Conf.Format.XRAY))
        val hex = Conf.xrayI1(p, o)
        val noises = JSONArray().put(obj("delay" to "1-2", "packet" to hex, "type" to "hex"))
        if (!o.noJunk) {
            val count = a.getValue("jc").toIntOrNull() ?: throw IllegalArgumentException("Invalid Jc")
            require(count in 0..128) { "Jc out of range" }
            val min = a.getValue("jmin").toIntOrNull() ?: throw IllegalArgumentException("Invalid Jmin")
            val max = a.getValue("jmax").toIntOrNull() ?: throw IllegalArgumentException("Invalid Jmax")
            require(min in 0..65535 && max in min..65535)
            repeat(count) { noises.put(obj("delay" to "1-3", "packet" to "$min-$max", "type" to "rand")) }
        }
        val peer = obj("allowedIPs" to arr(p.allowedIps), "endpoint" to Conf.endpoint(p, o), "publicKey" to p.publicKey)
        p.presharedKey?.let { peer.put("preSharedKey", it) }
        Conf.keepalive(p, o)?.let { peer.put("keepAlive", it) }
        val sniff = obj("destOverride" to arr(listOf("http", "tls")), "enabled" to true)
        val inbounds = arr(listOf(
            obj("listen" to "127.0.0.1", "port" to 10808, "protocol" to "socks", "settings" to obj("auth" to "noauth", "udp" to true), "sniffing" to sniff, "tag" to "socks-in"),
            obj("listen" to "127.0.0.1", "port" to 10809, "protocol" to "http", "settings" to obj(), "sniffing" to sniff, "tag" to "http-in")))
        val dns = p.dns.ifEmpty { listOf("1.1.1.1", "1.0.0.1") }
        val outbounds = arr(listOf(
            obj("protocol" to "wireguard", "settings" to obj("address" to arr(p.addresses), "mtu" to Conf.mtu(p, o), "peers" to arr(listOf(peer)), "secretKey" to p.privateKey, "remoteDNS" to arr(dns)),
                "streamSettings" to obj("sockopt" to obj("dialerProxy" to "noise-out")), "tag" to "proton"),
            obj("protocol" to "freedom", "settings" to obj("domainStrategy" to "AsIs", "noises" to noises), "tag" to "noise-out")))
        val result = obj("dns" to obj("servers" to arr(dns)),
            "inbounds" to inbounds, "log" to obj("loglevel" to "warning"), "meta" to null,
            "outbounds" to outbounds, "remarks" to p.name.replace("-FREE", "").replace(Regex("[^a-zA-Z0-9]"), "_"),
            "routing" to obj("domainStrategy" to "AsIs", "rules" to arr(listOf(obj("network" to "tcp,udp", "outboundTag" to "proton", "type" to "field")))))
        return Conf.Output(Conf.fileName(p, index, "json"), result.toString(4) + "\n")
    }

    data class Batch(val outputs: List<Conf.Output>, val errors: List<String>,
                     val editorOptions: Conf.Options? = null)

    private fun effectiveOptions(configs: List<ProtonParser.Config>, o: Conf.Options,
                                 checkCancelled: () -> Unit): Conf.Options {
        if (configs.isEmpty()) return o
        fun <T> common(values: List<T>): T? = values.firstOrNull()?.takeIf { first -> values.all { it == first } }
        // Only materialize values that are identical for every source. A mixed
        // batch keeps per-source defaults instead of overwriting a different peer.
        checkCancelled()
        val ports = configs.map { Conf.port(it, o) }
        val mtus = configs.map { Conf.mtu(it, o) }
        val keepalives = configs.map { Conf.keepalive(it, o) }
        val awg = configs.map { checkCancelled(); Conf.awg(it, o) }
        val padding = if (o.noJunk || o.format == Conf.Format.XRAY) o.paddingHeaders else
            ProtonAwgValidation.paddingHeaderKeys.mapNotNull { key ->
                common(awg.map { it[key] })?.let { key to it }
            }.toMap()
        val signatures = when (o.format) {
            Conf.Format.WIRESOCK -> o.i
            Conf.Format.XRAY -> {
                val hex = common(configs.map { checkCancelled(); Conf.xrayI1(it, o) })
                listOf(hex?.let { "<b 0x$it>" } ?: o.i.first()) + o.i.drop(1)
            }
            else -> {
                val all = configs.map { checkCancelled(); Conf.signatures(it, o) }
                o.i.mapIndexed { i, previous -> common(all.map { it[i] }) ?: previous }
            }
        }
        return o.copy(port = common(ports) ?: o.port, mtu = common(mtus) ?: o.mtu,
            keepalive = common(keepalives) ?: o.keepalive, paddingHeaders = padding, i = signatures)
    }

    private fun editorOptions(configs: List<Pair<String, ProtonParser.Config>>, o: Conf.Options,
                              errors: List<String>, checkCancelled: () -> Unit): Conf.Options? =
        if (errors.isEmpty()) effectiveOptions(configs.map { it.second }, o, checkCancelled) else null

    private fun sourceLabel(name: String): String =
        name.filterNot { it.isISOControl() }.take(160).ifBlank { "Unnamed configuration" }

    fun convert(sources: List<ProtonParser.Source>, o: Conf.Options,
                checkCancelled: () -> Unit = {}): Batch {
        checkCancelled()
        Conf.validate(o)
        require(sources.size <= ProtonImport.MAX_FILES) { "Maximum 100 configurations" }
        val errors = mutableListOf<String>()
        // Compare parsed fields except the display name. Preserve distinct
        // credentials, endpoint ports, DNS, routes and obfuscation settings.
        val seen = mutableSetOf<ProtonParser.Config>()
        var remaining = ProtonImport.MAX_BATCH_BYTES
        val configs = sources.mapNotNull { source ->
            checkCancelled()
            try {
                val size = ProtonImport.size(source.text)
                require(size <= remaining) { "Combined import exceeds 16 MiB" }
                remaining -= size
                val p = ProtonParser.parse(source)
                if (!seen.add(p.copy(name = ""))) {
                    errors += "${sourceLabel(source.name)}: Duplicate configuration (skipped)"
                    null
                } else source.name to p
            } catch (e: IllegalArgumentException) {
                errors += "${sourceLabel(source.name)}: ${e.message ?: "Invalid configuration"}"
                null
            }
        }
        checkCancelled()
        if (configs.isEmpty()) return Batch(emptyList(), errors)
        if (o.format == Conf.Format.CLASH) {
            val output = clashBatch(configs, o, errors, checkCancelled)
            checkCancelled()
            return Batch(listOfNotNull(output), errors, editorOptions(configs, o, errors, checkCancelled))
        }
        val used = mutableSetOf<String>()
        // Most Proton profiles share their route set. Reuse only the last
        // result within this batch; never retain imported data globally.
        val routes = ProtonNetwork.RouteMemo()
        val outputs = configs.mapIndexedNotNull { index, (sourceName, p) ->
            checkCancelled()
            try {
                val output = if (o.format == Conf.Format.XRAY) xray(p, o, index)
                    else Conf.exportWithRoutes(p, o, index, routes::resolve)
                var name = output.fileName
                var suffix = 2
                while (!used.add(name.lowercase(Locale.ROOT))) {
                    name = output.fileName.substringBeforeLast('.') + "_${suffix++}." + output.fileName.substringAfterLast('.')
                }
                output.copy(fileName = name)
            } catch (e: IllegalArgumentException) {
                errors += "${sourceLabel(sourceName)}: ${e.message ?: "Invalid configuration"}"
                null
            }
        }
        checkCancelled()
        return Batch(outputs, errors, editorOptions(configs, o, errors, checkCancelled))
    }
}
