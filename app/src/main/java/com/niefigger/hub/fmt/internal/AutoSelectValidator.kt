package com.niefigger.hub.fmt.internal

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.v2ray.StandardV2RayBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.util.encoding.Base64Codec
import com.niefigger.hub.fmt.v2ray.XrayMemberField
import org.json.JSONObject
import java.net.URI

/** The sole admission boundary for untrusted saved definitions. Never attach parser causes to diagnostics. */
internal object AutoSelectValidator {
    class Member(val tag: String, val proxy: AbstractBean, val publicServerOnly: Boolean = false) {
        val capabilities = MemberCapabilities(proxy)
    }
    class Plan(
        val members: List<Member>, val algorithm: SelectionStrategy, val policy: LoadPolicy?, observer: Observation?,
        val providerTag: String? = null,
        val weights: SelectionWeights? = null,
    ) {
        val monitor = observer ?: Observation(null)
        init {
            require((algorithm == SelectionStrategy.leastLoad) == (policy != null))
            require(algorithm.weighted == (weights != null))
            weights?.let { require(it.entries.map { e -> e.tag } == members.map { m -> m.tag }) }
            require(algorithm.weighted || monitor.kind != ObservationKind.NONE ||
                algorithm == SelectionStrategy.random || algorithm == SelectionStrategy.roundRobin)
        }
        val strategy get() = algorithm.name
        val load get() = policy?.native()
        val observer get() = monitor.native()
    }

    private class MemberError(index: Int, transport: String, field: String) :
        IllegalArgumentException("Auto Select validation stage=member index=$index transport=$transport field=$field") {
        val problem = if (transport == "unknown") DefinitionProblem.UNSUPPORTED_TRANSPORT
            else DefinitionProblem.UNSUPPORTED_TRANSPORT_SETTINGS
    }

    fun <T> checked(block: () -> T): T = try {
        block()
    } catch (e: DefinitionFailure) {
        throw e
    } catch (e: MemberError) {
        throw e
    } catch (e: MissingConnectivityProxy) {
        throw e
    } catch (_: Exception) {
        throw IllegalArgumentException("Invalid or unsupported Auto Select definition")
    }

    fun problem(error: Exception): DefinitionProblem = when (error) {
        is DefinitionFailure -> error.problem
        is MissingConnectivityProxy -> DefinitionProblem.UNSUPPORTED_OBSERVER
        is MemberError -> error.problem
        else -> DefinitionProblem.INVALID_DEFINITION
    }

    /** Check the stream before constructing a recursive JSON tree. Android JSONObject accepts duplicate keys. */
    fun checkJson(source: String, envelope: Boolean = false) = checked {
        val limit = AutoSelectBean.MAX_DEFINITION_LENGTH * (if (envelope) 2 else 1)
        if (!(source.length in 1..limit && source.toByteArray().size <= limit)) DefinitionProblem.LIMIT_EXCEEDED.reject()
        var budget = 100000
        JsonReader(source.reader()).use { reader ->
            fun visit(depth: Int) {
                if (!(depth <= 24 && --budget >= 0)) DefinitionProblem.LIMIT_EXCEEDED.reject()
                when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        val seen = hashSetOf<String>()
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val name = reader.nextName()
                            require(name.length <= 256 && seen.add(name))
                            visit(depth + 1)
                        }
                        reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        while (reader.hasNext()) visit(depth + 1)
                        reader.endArray()
                    }
                    JsonToken.STRING -> if (!(reader.nextString().length <= 65536)) DefinitionProblem.LIMIT_EXCEEDED.reject()
                    JsonToken.NUMBER -> if (!(reader.nextString().length <= 64)) DefinitionProblem.LIMIT_EXCEEDED.reject()
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    JsonToken.NULL -> {
                        require(envelope)
                        reader.nextNull()
                    }
                    else -> error("Invalid token")
                }
            }
            visit(0)
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
    }

    @JvmStatic
    fun validate(bean: AutoSelectBean): Plan = checked {
        require(bean.customOutboundJson.isNullOrBlank() && bean.customConfigJson.isNullOrBlank())
        val encoded = requireNotNull(bean.definition)
        checkJson(encoded)
        val d = JSONObject(encoded)
        d.only("version", "tag", "fallbackPolicy", "sourceFallbackTag", "members", "strategy",
            "monitorKind", "monitorSettings", "observedTags", "weights")
        require(d.text("fallbackPolicy") == "fail-closed")
        val group = d.text("tag")
        if (d.has("sourceFallbackTag")) d.text("sourceFallbackTag")
        val tags = linkedSetOf<String>()
        val members = d.getJSONArray("members").items(1).mapIndexed { index, item ->
            val source = item as JSONObject
            val tag = source.text("tag")
            require(tag != group && tags.add(tag))
            try {
                Member(tag, member(source))
            } catch (e: Exception) {
                val stream = source.optJSONObject("streamSettings")
                val transport = (stream?.opt("network") ?: stream?.opt("method") ?: "tcp").takeIf {
                    it in setOf("tcp", "raw", "grpc", "ws", "httpupgrade", "hysteria", "xhttp", "splithttp")
                } as? String ?: "unknown"
                if (e is DefinitionFailure) throw e
                if (transport in setOf("xhttp", "splithttp")) DefinitionProblem.XHTTP_TLS.reject()
                throw MemberError(index + 1, transport, (e as? XrayMemberField)?.safeName ?: "settings")
            }
        }
        val options = d.getJSONObject("strategy")
        val strategy = options.text("type")
        val algorithm = SelectionStrategy.valueOf(strategy)
        require(d.get("version") == (if (algorithm.weighted) 2 else 1))
        require(d.has("weights") == algorithm.weighted)
        val weights = if (algorithm.weighted) {
            options.only("type")
            SelectionWeights.read(d.getJSONArray("weights"), tags)
        } else null
        val load = try { if (algorithm.weighted) null else AutoSelectSettings.load(options) }
        catch (_: Exception) { DefinitionProblem.UNSUPPORTED_STRATEGY_SETTINGS.reject() }
        val observed = d.getJSONArray("observedTags").items()
        val kind = d.text("monitorKind")
        val observer = if (kind == "NONE") {
            require((algorithm.weighted || strategy in setOf("random", "roundRobin")) && observed.isEmpty() && !d.has("monitorSettings"))
            null
        } else {
            require(observed.size == tags.size && observed.toSet() == tags)
            try { AutoSelectSettings.observer(kind, d.getJSONObject("monitorSettings"), tags) }
            catch (e: MissingConnectivityProxy) { throw e }
            catch (_: Exception) { DefinitionProblem.UNSUPPORTED_OBSERVER.reject() }
        }
        Plan(members, algorithm, load, observer, group, weights)
    }

    private fun host(text: String) {
        require(text.length in 1..253 && text.none { it.isWhitespace() || it in "/@?#%[]" })
        val authority = if (':' in text) "[$text]" else text
        require(URI("https://$authority").host != null)
    }

    private fun member(source: JSONObject): AbstractBean {
        source.only("tag", "protocol", "settings", "streamSettings", "name", "remarks", "mux")
        if (source.has("mux")) source.getJSONObject("mux").run {
            only("enabled")
            require(get("enabled") == false)
        }
        val stream = source.optJSONObject("streamSettings") ?: JSONObject()
        stream.optJSONObject("sockopt")?.only("tcpFastOpen", "tcpKeepAliveInterval", "tcpKeepAliveIdle")
        val network = stream.opt("network") ?: stream.opt("method") ?: "tcp"
        require(network in setOf("tcp", "raw", "grpc", "ws", "httpupgrade", "hysteria", "xhttp", "splithttp"))
        // No secondary download dialers, endpoint wrappers, local helpers or group dependencies.
        require(source.text("protocol") in setOf("vless", "vmess", "trojan", "http", "socks", "shadowsocks", "hysteria"))
        if (network == "xhttp" || network == "splithttp") {
            if (source.text("protocol") != "vless") DefinitionProblem.UNSUPPORTED_TRANSPORT.reject()
            SelectionXhttp.source(stream)
        }
        val bean = XrayJsonImport.parseMember(source)
        validatePhysical(bean)
        if (bean is StandardV2RayBean && bean.realityPubKey.isNotBlank()) {
            val tls = stream.getJSONObject("realitySettings")
            require(!tls.has("show") || tls.get("show") == false)
            require(!tls.has("spiderX") || tls.get("spiderX") == "")
        }
        return bean
    }

    internal fun validatePhysical(bean: AbstractBean) {
        host(bean.serverAddress)
        require(bean.serverPort in 1..65535)
        if (bean is HysteriaBean) {
            require(!bean.allowInsecure && bean.protocolVersion == 2)
            if (bean.sni.isNotEmpty()) host(bean.sni)
        }
        if (bean is StandardV2RayBean) {
            if (bean.type == "xhttp") {
                SelectionXhttp.physical(bean)
                if (bean.host.isNotEmpty()) host(bean.host)
            } else require(bean.type in setOf("tcp", "grpc", "ws", "httpupgrade"))
            require(!bean.allowInsecure && !bean.tlsDisableSni)
            if (bean.sni.isNotEmpty()) host(bean.sni)
            require(bean.tlsMinVersion in setOf("", "1.2", "1.3") && bean.tlsMaxVersion in setOf("", "1.2", "1.3"))
            require(bean.utlsFingerprint in setOf("", "chrome", "firefox", "edge", "safari", "360", "qq",
                "ios", "android", "random", "randomized"))
            if (bean.realityPubKey.isNotBlank()) {
                val key = Base64Codec.decodeUrl(bean.realityPubKey)
                require(key.size == 32 && key.any { it != 0.toByte() } &&
                    Base64Codec.encodeUrlWithoutPadding(key) == bean.realityPubKey)
                require(bean.sni.isNotBlank() && bean.realityShortId.matches(Regex("(?:[0-9a-fA-F]{2}){0,8}")))
            }
            if (bean is VMessBean) {
                require(java.util.UUID.fromString(bean.uuid).toString().equals(bean.uuid, true))
                if (bean.isVLESS) {
                    require(bean.vlessEncryption in setOf("", "none"))
                    if (bean.encryption == "xtls-rprx-vision") require(bean.type == "tcp" && bean.security == "tls")
                } else require(bean.encryption in setOf("auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero"))
            }
        }
    }
}
