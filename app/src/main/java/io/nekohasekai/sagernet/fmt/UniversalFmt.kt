package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.mieru.MieruBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.ssh.SSHBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.TrojanGoBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.neko.NekoBean
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSBean
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Bounds apply to one shared profile, not to an entire subscription document. */
internal object SnPayload {
    const val MAX_PROFILE_BYTES = 4 * 1024 * 1024
    private const val MAX_COMPRESSED_BYTES = MAX_PROFILE_BYTES + 65536
    private const val MAX_ENCODED_CHARS = ((MAX_COMPRESSED_BYTES + 2) / 3) * 4

    fun decode(text: String, compressed: Boolean): ByteArray {
        require(text.length in 1..MAX_ENCODED_CHARS) { "SN payload too large or empty" }
        val bytes = Base64.getDecoder().decode(text.replace('-', '+').replace('_', '/')
            .filterNot { it.isWhitespace() })
        require(bytes.isNotEmpty() && bytes.size <= MAX_COMPRESSED_BYTES) { "Invalid SN payload size" }
        if (!compressed) {
            require(bytes.size <= MAX_PROFILE_BYTES) { "SN profile too large" }
            return bytes
        }
        val inflater = Inflater()
        try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                require(out.size() <= MAX_PROFILE_BYTES - count) { "SN profile too large" }
                out.write(buffer, 0, count)
                if (count == 0 && !inflater.finished()) {
                    throw IllegalArgumentException("Truncated or invalid SN compressed stream")
                }
            }
            require(inflater.remaining == 0 && out.size() > 0) { "Trailing or empty SN compressed stream" }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    fun encode(bytes: ByteArray): String {
        require(bytes.size in 1..MAX_PROFILE_BYTES) { "SN profile too large or empty" }
        val deflater = Deflater(9)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                require(count > 0 || deflater.finished()) { "SN compression failed" }
                require(out.size() <= MAX_COMPRESSED_BYTES - count) { "SN compressed profile too large" }
                out.write(buffer, 0, count)
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
        } finally {
            deflater.end()
        }
    }
}

fun parseUniversal(link: String): AbstractBean {
    require(link.startsWith("sn://")) { "Invalid SN link scheme" }
    val body = link.substringAfter("sn://")
    val compressed = '?' in body
    val delimiter = if (compressed) '?' else ':'
    require(delimiter in body) { "Missing SN payload" }
    val type = body.substringBefore(delimiter)
    // Explicit schema versions, including the outer versions of HTTP/Trojan.
    // Nested StandardV2RayBean and AbstractBean versions are checked separately.
    val (bean, version) = when (type) {
        "socks" -> SOCKSBean() to 3
        "http" -> HttpBean() to 1
        "ss" -> ShadowsocksBean() to 4
        "vmess" -> VMessBean() to 14
        "trojan" -> TrojanBean() to 2
        "trojan-go" -> TrojanGoBean() to 1
        "mieru" -> MieruBean() to 0
        "naive" -> NaiveBean() to 4
        "hysteria" -> HysteriaBean() to 10
        "ssh" -> SSHBean() to 2
        "wg" -> WireGuardBean() to 7
        "tuic" -> TuicBean() to 4
        "anytls" -> AnyTLSBean() to 3
        "shadowtls" -> ShadowTLSBean() to 0
        "neko" -> NekoBean() to 0
        "config" -> ConfigBean() to 0
        else -> throw IllegalArgumentException("Unsupported SN profile type")
    }
    return KryoConverters.deserializeShare(bean, SnPayload.decode(body.substringAfter(delimiter), compressed), version)
}

fun AbstractBean.toUniversalLink(): String {
    val type = TypeMap.reversed[ProxyEntity().putBean(this).type]
        ?: throw IllegalArgumentException("Profile has no portable SN link")
    return "sn://$type?" + SnPayload.encode(KryoConverters.serialize(this))
}

internal fun parseUniversalSubscription(data: String): ProxyGroup {
    val group = KryoConverters.deserializeShare(ProxyGroup().apply { export = true }, SnPayload.decode(data, true), 0)
    require(group.type == GroupType.SUBSCRIPTION && !group.subscription?.link.isNullOrBlank()) {
        "Invalid SN subscription"
    }
    group.export = false
    return group
}

fun ProxyGroup.toUniversalLink(): String {
    require(type == GroupType.SUBSCRIPTION && subscription != null) { "Not a subscription group" }
    val previous = export
    try {
        export = true
        return "sn://subscription?" + SnPayload.encode(KryoConverters.serialize(this))
    } finally {
        export = previous
    }
}
