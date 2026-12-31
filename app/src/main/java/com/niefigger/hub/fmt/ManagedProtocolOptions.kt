package com.niefigger.hub.fmt

import com.niefigger.hub.BuildConfig
import com.niefigger.hub.SingBoxOptions.SingBoxOption
import com.niefigger.hub.SingBoxOptions.CustomSingBoxOption
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.hysteria.buildSingBoxOutboundHysteriaBean
import com.niefigger.hub.fmt.mieru.MieruBean
import com.niefigger.hub.fmt.mieru.buildSingBoxOutboundMieruBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.naive.buildNativeNaiveOutbound
import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean
import com.niefigger.hub.fmt.shadowsocks.buildSingBoxOutboundShadowsocksBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.socks.buildSingBoxOutboundSocksBean
import com.niefigger.hub.fmt.ssh.SSHBean
import com.niefigger.hub.fmt.ssh.buildSingBoxOutboundSSHBean
import com.niefigger.hub.fmt.trojan_go.TrojanGoBean
import com.niefigger.hub.fmt.trojan_go.buildNativeTrojanGoOutbound
import com.niefigger.hub.fmt.tuic.TuicBean
import com.niefigger.hub.fmt.tuic.buildSingBoxOutboundTuicBean
import com.niefigger.hub.fmt.v2ray.StandardV2RayBean
import com.niefigger.hub.fmt.v2ray.buildSingBoxOutboundStandardV2RayBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.wireguard.buildSingBoxEndpointWireguardBean
import com.niefigger.hub.fmt.anytls.AnyTLSBean
import com.niefigger.hub.fmt.anytls.buildSingBoxOutboundAnyTLSBean
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.config.MasqueImport
import org.json.JSONObject
import com.niefigger.hub.fmt.shadowtls.ShadowTLSBean
import com.niefigger.hub.fmt.shadowtls.buildSingBoxOutboundShadowTLSBean

/** Build native protocol options; chain topology and runtime resources stay with the caller. */
internal fun buildManagedProtocolOptions(bean: AbstractBean, forExport: Boolean, strictTls: Boolean = false): SingBoxOption {
    return when (bean) {
        is ConfigBean -> {
            require(!com.niefigger.hub.fmt.config.MasqueHandshake.recognizesText(bean.config)) { "HD5 requires a standalone VPN profile" }
            require(!com.niefigger.hub.fmt.config.ProtonWarpProfile.isProfile(bean)) { "Proton over WARP requires managed graph rendering" }
            val config = if (bean.type == 1) {
                val parsed = JSONObject(bean.config)
                val normalized = MasqueImport.normalize(parsed)
                // Only rewrite the LxBox dialect. Native and unrelated custom
                // JSON must retain their exact original representation.
                if (normalized === parsed) bean.config else normalized.toString()
            } else bean.config
            CustomSingBoxOption(config)
        }

        is ShadowTLSBean -> // before StandardV2RayBean
            buildSingBoxOutboundShadowTLSBean(bean)

        is StandardV2RayBean -> // http/trojan/vmess/vless
            buildSingBoxOutboundStandardV2RayBean(bean, strictTls)

        is HysteriaBean ->
            buildSingBoxOutboundHysteriaBean(bean, strictTls)

        is TrojanGoBean ->
            buildNativeTrojanGoOutbound(bean)

        is MieruBean ->
            buildSingBoxOutboundMieruBean(bean)

        is NaiveBean -> {
            check(forExport || BuildConfig.NATIVE_NAIVE) {
                "NaiveProxy requires a Cronet-enabled build of NieFigger Hub"
            }
            buildNativeNaiveOutbound(bean)
        }

        is TuicBean ->
            buildSingBoxOutboundTuicBean(bean)

        is SOCKSBean ->
            buildSingBoxOutboundSocksBean(bean)

        is ShadowsocksBean ->
            buildSingBoxOutboundShadowsocksBean(bean)

        is WireGuardBean -> // WireGuard / AmneziaWG: endpoint (1.13+)
            buildSingBoxEndpointWireguardBean(bean, fastHandshakeRetry = !forExport)

        is SSHBean ->
            buildSingBoxOutboundSSHBean(bean)

        is AnyTLSBean ->
            buildSingBoxOutboundAnyTLSBean(bean)

        else -> throw IllegalStateException("can't reach")
    }
}
