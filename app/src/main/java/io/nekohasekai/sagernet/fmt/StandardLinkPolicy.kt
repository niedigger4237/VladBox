package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.hysteria.canShareStandardLink
import io.nekohasekai.sagernet.fmt.mieru.MieruBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.TrojanGoBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.XhttpExtra
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.anytls.validateAnyTlsShareExtras
import io.nekohasekai.sagernet.fmt.trojan_go.validTrojanGoEncryption
import io.nekohasekai.sagernet.fmt.socks.decodeLegacySocksBase64
import org.json.JSONObject
import java.util.Base64

/** Conservative capability check for the current URI serializers.
 * A standard URI must not silently discard active client options.
 * This is not a claim that every third-party client implements every URI field.
 * Profiles are initialized by the database/import path before this check.
 */
internal object StandardLinkPolicy {
    private fun blank(vararg fields: String?): Boolean = fields.all { it.isNullOrBlank() }

    private fun tlsOptionsRepresentable(raw: String?, multi: Boolean): Boolean = runCatching {
        val obj = JSONObject(raw.orEmpty().ifBlank { "{}" })
        if (obj.length() == 0) return@runCatching true
        if (obj.length() != 1) return@runCatching false
        val pins = obj.optJSONArray("certificate_public_key_sha256") ?: return@runCatching false
        pins.length() > 0 && (multi || pins.length() == 1) && (0 until pins.length()).all {
            val pin = pins.opt(it) as? String ?: return@all false
            runCatching { Base64.getDecoder().decode(pin).size == 32 }.getOrDefault(false)
        }
    }.getOrDefault(false)

    fun supports(bean: AbstractBean): Boolean {
        if (!blank(bean.customOutboundJson, bean.customConfigJson) || bean.serverAddress.isNullOrBlank()) return false
        if (bean !is HysteriaBean && bean.serverPort !in 1..65535) return false
        return when (bean) {
            is HttpBean -> standard(bean) && bean.type == "tcp" && blank(bean.utlsFingerprint,
                bean.realityPubKey, bean.realityShortId, bean.realityMldsa65Verify, bean.certificates) &&
                bean.packetEncoding == 0 && bean.vlessNetwork.isBlank() &&
                !(bean.security != "tls" && (bean.allowInsecure || !blank(bean.alpn, bean.tlsPubKeySha256)))
            is VMessBean -> standard(bean) && (bean.isVLESS ||
                bean.certificates.isBlank()) &&
                !bean.globalPadding && !bean.authenticatedLength
            is TrojanBean -> standard(bean) && (bean.type != "kcp" || blank(bean.kcpHeader, bean.kcpSeed))
            is SOCKSBean -> !bean.sUoT && blank(bean.outboundNetwork, bean.outboundDialer) &&
                bean.protocol in setOf(SOCKSBean.PROTOCOL_SOCKS4, SOCKSBean.PROTOCOL_SOCKS4A, SOCKSBean.PROTOCOL_SOCKS5) &&
                (bean.protocol == SOCKSBean.PROTOCOL_SOCKS5 || bean.password.isBlank()) &&
                !ambiguousSocksUsername(bean)
            is ShadowsocksBean -> !bean.sUoT && !bean.enableMux && blank(bean.outboundNetwork, bean.outboundDialer)
            is NaiveBean -> !bean.sUoT && bean.proto in setOf("https", "quic") && bean.memoryProfile == "automatic" &&
                (bean.username.isNotBlank() || bean.password.isBlank()) && bean.insecureConcurrency >= 0
            is HysteriaBean -> bean.protocolVersion in 1..2 && bean.canShareStandardLink() &&
                (bean.protocolVersion == 1 || tlsOptionsRepresentable(bean.quicTlsOptions, true))
            is TuicBean -> bean.protocolVersion == 5 && bean.mtu == 1400 && !bean.fastConnect &&
                bean.udpRelayMode in setOf("native", "quic") && !(bean.tuicUdpOverStream && bean.udpRelayMode == "quic") &&
                !bean.tuicDisablePathMtu && blank(bean.caText, bean.customJSON, bean.outboundDialer,
                    bean.tuicNetwork, bean.tuicIdleTimeout, bean.tuicKeepAlive, bean.tuicStreamWindow,
                    bean.tuicConnectionWindow, bean.tuicMaxStreams, bean.tuicInitialPacket) &&
                tlsOptionsRepresentable(bean.quicTlsOptions, false)
            is AnyTLSBean -> blank(bean.certificates, bean.echConfig, bean.idleSessionCheckInterval,
                bean.idleSessionTimeout, bean.minIdleSession, bean.clientMetadata, bean.outboundDialer) &&
                anyTlsExtras(bean.tlsExtras, bean.sni)
            is MieruBean -> bean.protocol in setOf("TCP", "UDP") && bean.mtu > 0 &&
                bean.username.isNotEmpty() && bean.password.isNotEmpty() &&
                (bean.protocol == "UDP" || bean.mtu == 1400)
            is TrojanGoBean -> bean.type in setOf("original", "ws") &&
                bean.password.isNotEmpty() && validTrojanGoEncryption(bean.encryption) &&
                (bean.type != "ws" || bean.path.startsWith("/"))
            // WireGuard/AWG, SSH, ShadowTLS, raw config and internal profiles
            // have no standard URI serializer in this application.
            else -> false
        }
    }

    // Passwordless SOCKS5 usernames can be mistaken for legacy base64 user:pass.
    private fun ambiguousSocksUsername(bean: SOCKSBean): Boolean {
        if (bean.protocol != SOCKSBean.PROTOCOL_SOCKS5 || bean.password.isNotBlank() || bean.username.isBlank()) return false
        return runCatching {
            val decoded = decodeLegacySocksBase64(bean.username)
            decoded.contains(":") && decoded.none { it.isISOControl() }
        }.getOrDefault(false)
    }

    private fun anyTlsExtras(raw: String?, sni: String): Boolean = runCatching {
        val obj = JSONObject(raw.orEmpty().ifBlank { "{}" })
        validateAnyTlsShareExtras(obj, sni)
        obj.keys().asSequence().all { key ->
            key in setOf("reality_public_key", "reality_short_id", "certificate_public_key_sha256") &&
                obj.opt(key) is String
        }
    }.getOrDefault(false)

    private fun standard(bean: StandardV2RayBean): Boolean = with(bean) {
        if (type !in setOf("tcp", "ws", "http", "httpupgrade", "grpc", "xhttp", "kcp") ||
            security !in setOf("none", "tls")) return false
        if (enableMux || enableECH || tlsDisableSni || tlsFragment || tlsRecordFragment ||
            tlsKernelTx || tlsKernelRx || !blank(echConfig, echConfigPath, echQueryName,
                tlsCipherSuites, tlsMinVersion, tlsMaxVersion, tlsCurves, tlsHandshakeTimeout,
                tlsCertificatePath, tlsClientCertificate, tlsClientKey, tlsClientCertificatePath,
                tlsClientKeyPath, tlsEngine, tlsSpoof, tlsSpoofMethod, outboundDialer,
                transportHeaders, httpMethod, httpIdleTimeout, httpPingTimeout,
                kcpMtu, kcpTti, kcpUp, kcpDown, kcpRead, kcpWrite) ||
            grpcIdleTimeout != 0 || grpcPingTimeout != 0 || grpcPermitWithoutStream ||
            kcpCongestion) return false
        if (security == "none" && !blank(realityPubKey, realityShortId, realityMldsa65Verify)) return false
        if (security == "tls" && realityPubKey.isBlank() &&
            !blank(realityShortId, realityMldsa65Verify)) return false
        // The URI importer uses Host as a legacy SNI fallback.
        if (bean !is HttpBean && security == "tls" && sni.isBlank() &&
            host.isNotBlank() && !host.equals(serverAddress, ignoreCase = true)) return false
        if (packetEncoding !in 0..2 || wsMaxEarlyData < 0) return false
        if (type == "ws" && wsMaxEarlyData == 0 && earlyDataHeaderName.isNotBlank() &&
            (bean !is VMessBean || bean.isVLESS)) return false
        if (type == "xhttp") {
            // The standard serializer can normalize nested settings. Only
            // advertise it when the resulting transport keeps the same options.
            val reality = security == "tls" && realityPubKey.isNotBlank()
            val equivalent = runCatching {
                val before = XhttpExtra.toSingBox(xhttpExtra, xhttpMode, reality)
                val shared = XhttpExtra.toShareExtra(xhttpExtra, xhttpMode, reality)
                before == XhttpExtra.toSingBox(shared, xhttpMode, reality)
            }.getOrDefault(false)
            if (!equivalent) return false
        }
        true
    }
}
