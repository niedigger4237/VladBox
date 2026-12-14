package com.niefigger.hub.fmt.internal

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.http.HttpBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.v2ray.StandardV2RayBean
import com.niefigger.hub.fmt.v2ray.VMessBean

internal enum class SelectionStrategy { leastPing, leastLoad, random, roundRobin, weightedRandom, weightedRoundRobin;
    val weighted get() = this == weightedRandom || this == weightedRoundRobin
}
internal enum class ObservationKind { NONE, observatory, burstObservatory }

internal class LoadPolicy(options: Map<String, Any>) {
    class Cost(val match: String, val regexp: Boolean, val value: Double)
    val expected = options["expected"] as Int?
    val maxRTT = options["max_rtt"] as String?
    val tolerance = options["tolerance"] as Double?
    val baselines = (options["baselines"] as List<*>?)?.map { it as String }
    val costs = (options["costs"] as List<*>?)?.map {
        val rule = it as Map<*, *>
        Cost(rule["match"] as String, rule["regexp"] as Boolean, rule["value"] as Double)
    }

    fun native() = buildMap<String, Any> {
        expected?.let { put("expected", it) }
        maxRTT?.let { put("max_rtt", it) }
        tolerance?.let { put("tolerance", it) }
        baselines?.let { put("baselines", it) }
        costs?.let { put("costs", it.map { rule ->
            mapOf("match" to rule.match, "regexp" to rule.regexp, "value" to rule.value)
        }) }
    }
}

internal class Observation(options: Map<String, Any>?) {
    val kind = if (options == null) ObservationKind.NONE else ObservationKind.valueOf(options.getValue("type") as String)
    val destination = options?.get("destination") as String?
    val interval = options?.get("interval") as String?
    val timeout = options?.get("timeout") as String?
    val parallelism = options?.get("parallelism") as Int?
    val concurrency = options?.get("enable_concurrency") as Boolean?
    val sampling = options?.get("sampling") as Int?
    val method = options?.get("http_method") as String?
    val connectivity = options?.get("connectivity") as String?
    val controlTag = options?.get("connectivity_outbound") as String?

    fun native() = if (kind == ObservationKind.NONE) null else buildMap<String, Any> {
        put("type", kind.name)
        destination?.let { put("destination", it) }
        interval?.let { put("interval", it) }
        timeout?.let { put("timeout", it) }
        parallelism?.let { put("parallelism", it) }
        concurrency?.let { put("enable_concurrency", it) }
        sampling?.let { put("sampling", it) }
        method?.let { put("http_method", it) }
        connectivity?.let { put("connectivity", it) }
        controlTag?.let { put("connectivity_outbound", it) }
    }
}

internal class MemberCapabilities(bean: AbstractBean) {
    val protocol = when (bean) {
        is VMessBean -> if (bean.isVLESS) "vless" else "vmess"
        is HttpBean -> "http"
        is HysteriaBean -> "hysteria2"
        is ShadowsocksBean -> "shadowsocks"
        is SOCKSBean -> "socks"
        is com.niefigger.hub.fmt.trojan.TrojanBean -> "trojan"
        else -> error("Unsupported selection member")
    }
    val transport = when (bean) {
        is HysteriaBean -> "quic"
        is StandardV2RayBean -> bean.type
        else -> "native"
    }
    private val network = when (bean) {
        is HttpBean -> "tcp"
        is StandardV2RayBean -> bean.vlessNetwork
        is HysteriaBean -> bean.hy2Network
        is ShadowsocksBean -> bean.outboundNetwork
        is SOCKSBean -> if (bean.protocol < SOCKSBean.PROTOCOL_SOCKS5) "tcp" else bean.outboundNetwork
        else -> null
    }.orEmpty().trim()
    val tcp = network == "" || network == "tcp"
    val udp = network == "" || network == "udp"
}

/** Detached snapshot. No persistent compatibility flag and no invented document identifiers. */
internal class ProviderDefinition private constructor(row: ProxyEntity, val plan: AutoSelectValidator.Plan) {
    val sourceId = row.groupId
    val logicalId = row.id
    val uuid = row.uuid
    val displayName = row.displayName()
    val tag = requireNotNull(plan.providerTag)
    val providerDocumentId: String? = null
    val originalDocumentName: String? = row.autoSelectBean?.originalDocumentName // v1 retains only the rendered label
    val canRender = plan.monitor.kind == ObservationKind.NONE || plan.members.all { it.capabilities.tcp }

    sealed interface Compatibility {
        class Checked(val definition: ProviderDefinition) : Compatibility
        class Rejected(val problem: DefinitionProblem) : Compatibility
    }

    companion object {
        fun inspect(row: ProxyEntity): Compatibility = try {
            val definition = read(row)
            if (definition.canRender) Compatibility.Checked(definition)
            else Compatibility.Rejected(DefinitionProblem.UNSUPPORTED_TRANSPORT_SETTINGS)
        } catch (e: IllegalArgumentException) {
            Compatibility.Rejected(AutoSelectValidator.problem(e))
        }

        fun read(row: ProxyEntity): ProviderDefinition {
            require(row.type == ProxyEntity.TYPE_AUTO_SELECT)
            return ProviderDefinition(row, AutoSelectValidator.validate(requireNotNull(row.autoSelectBean)))
        }
    }
}
