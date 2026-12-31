package com.niefigger.hub.fmt

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.http.HttpBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.mieru.MieruBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.ssh.SSHBean
import com.niefigger.hub.fmt.trojan_go.TrojanGoBean
import com.niefigger.hub.fmt.tuic.TuicBean
import com.niefigger.hub.fmt.v2ray.StandardV2RayBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.ProxyChainTransportPolicy.Network
import com.niefigger.hub.fmt.shadowtls.ShadowTLSBean
import com.niefigger.hub.fmt.config.ConfigBean

internal fun describeChainTransport(profile: ProxyEntity): ProxyChainTransportPolicy.Hop =
    describeChainTransport(profile.requireBean(), "${profile.displayType()} (${profile.id})", profile.needExternal())

/** Also used before imported profiles have been assigned database IDs. */
internal fun describeChainTransport(bean: AbstractBean, name: String, external: Boolean = false): ProxyChainTransportPolicy.Hop {
    // Custom overrides can change transport and network; don't assume their semantics.
    if (bean is ConfigBean || bean.customOutboundJson.isNotBlank() || bean.customConfigJson.isNotBlank())
        return ProxyChainTransportPolicy.Hop(name, null, null)
    val tcp = Network.TCP
    val udp = Network.UDP
    val tcpOnly = setOf(tcp)
    fun restricted(value: String?): Set<Network>? = when (value) {
        "tcp" -> tcpOnly
        "udp" -> setOf(udp)
        else -> null
    }
    val required = when (bean) {
        is NaiveBean -> if (bean.proto == "quic") udp else if (bean.proto == "https") tcp else null
        is HysteriaBean -> if (!external) udp else null
        is WireGuardBean -> if (com.niefigger.hub.fmt.wireguard.isProtonStreamTransport(bean.wgTransport)) tcp else udp
        is TuicBean -> udp
        is MieruBean -> when (bean.protocol) { "TCP" -> tcp; "UDP" -> udp; else -> null }
        is HttpBean, is ShadowTLSBean, is SSHBean, is SOCKSBean, is TrojanGoBean -> tcp
        is StandardV2RayBean -> when (bean.type) {
            "quic", "kcp" -> udp
            "tcp", "ws", "http", "grpc", "httpupgrade" -> tcp
            else -> null
        }
        else -> null
    }
    val provides = when (bean) {
        is NaiveBean -> if (bean.sUoT) null else tcpOnly
        is WireGuardBean -> setOf(tcp, udp)
        is HttpBean, is SSHBean, is ShadowTLSBean -> tcpOnly
        is SOCKSBean -> if (bean.protocol != SOCKSBean.PROTOCOL_SOCKS5) tcpOnly else null
        is HysteriaBean -> if (bean.protocolVersion == 2) restricted(bean.hy2Network) else null
        is TuicBean -> restricted(bean.tuicNetwork)
        is StandardV2RayBean -> restricted(bean.vlessNetwork)
        else -> null
    }
    return ProxyChainTransportPolicy.Hop(name, required, provides,
        fixedWireGuardListenPort = (bean as? WireGuardBean)?.wgListenPort ?: 0)
}

/** Validate the expanded dial order before allocating any chain resources. */
internal fun validateBuildChain(profileList: List<ProxyEntity>) {
    require(profileList.none { it.type == ProxyEntity.TYPE_NEKO }) { ProxyEntity.LEGACY_NEKO_UNSUPPORTED }
    require(profileList.none { (it.requireBean() as? ConfigBean)?.let { bean -> com.niefigger.hub.fmt.config.ProtonWarpProfile.isProfile(bean) || com.niefigger.hub.fmt.config.MasqueHandshake.isProfile(bean) } == true }) { "Proton over WARP must be used as a standalone managed profile" }
    require(profileList.none { (it.requireBean() as? ConfigBean)?.type == 0 }) {
        "Full sing-box configurations cannot be used as individual chain hops"
    }
    profileList.dropLast(1).forEach { hop ->
        if (hop.needExternal()) {
            val bean = hop.requireBean()
            require(bean.canMapping() && bean !is HysteriaBean) {
                "External ${hop.displayType()} cannot be safely routed through a preceding proxy"
            }
        }
    }
    ProxyChainTransportPolicy.validate(profileList.asReversed().map { hop ->
        describeChainTransport(hop)
    })
}
