package com.niefigger.hub.fmt

import com.niefigger.hub.fmt.internal.AutoSelectAdmission
import com.niefigger.hub.GroupType
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.fmt.http.HttpBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.mieru.MieruBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.ssh.SSHBean
import com.niefigger.hub.fmt.trojan.TrojanBean
import com.niefigger.hub.fmt.trojan_go.TrojanGoBean
import com.niefigger.hub.fmt.tuic.TuicBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.anytls.AnyTLSBean
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.proxy.legacy.LegacyPluginBean
import com.niefigger.hub.fmt.shadowtls.ShadowTLSBean
import java.io.ByteArrayOutputStream
import com.niefigger.hub.util.encoding.Base64Codec
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Bounds apply to one shared profile, not to an entire subscription document. */
internal object SnPayload {
    const val MAX_PROFILE_BYTES = 4 * 1024 * 1024
    private const val MAX_COMPRESSED_BYTES = MAX_PROFILE_BYTES + 65536
    private const val MAX_ENCODED_CHARS = ((MAX_COMPRESSED_BYTES + 2) / 3) * 4

    fun decode(text: String, compressed: Boolean): ByteArray {
        require(text.length in 1..MAX_ENCODED_CHARS) { "SN payload too large or empty" }
        val bytes = Base64Codec.decode(text.replace('-', '+').replace('_', '/')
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
            return Base64Codec.encodeUrlWithoutPadding(out.toByteArray())
        } finally {
            deflater.end()
        }
    }
}

/** Single registry for the portable type and its current outer schema version.
 * Version numbers refer to the binary bean, not the URI compression format. */
internal object SnProfileSchema {
    data class Entry(val maxVersion: Int, val newBean: () -> AbstractBean)
    val entries: Map<String, Entry> = linkedMapOf(
        "socks" to Entry(3, ::SOCKSBean),
        "http" to Entry(1, ::HttpBean),
        "ss" to Entry(4, ::ShadowsocksBean),
        "vmess" to Entry(15, ::VMessBean),
        "trojan" to Entry(2, ::TrojanBean),
        "trojan-go" to Entry(1, ::TrojanGoBean),
        "mieru" to Entry(0, ::MieruBean),
        "naive" to Entry(4, ::NaiveBean),
        "hysteria" to Entry(10, ::HysteriaBean),
        "ssh" to Entry(2, ::SSHBean),
        "wg" to Entry(13, ::WireGuardBean),
        "tuic" to Entry(4, ::TuicBean),
        "anytls" to Entry(3, ::AnyTLSBean),
        "shadowtls" to Entry(0, ::ShadowTLSBean),
        "neko" to Entry(0, ::LegacyPluginBean),
        "config" to Entry(0, ::ConfigBean)
    )
}

fun parseUniversal(link: String): AbstractBean = parseUniversalBounded(link) {}

internal fun parseUniversalBounded(link: String, charge: (Int) -> Unit): AbstractBean {
    require(link.startsWith("sn://")) { "Invalid SN link scheme" }
    val body = link.substringAfter("sn://")
    val delimiter = if ('?' in body) '?' else ':'
    require(delimiter in body) { "Missing SN payload" }
    val schema = SnProfileSchema.entries[body.substringBefore(delimiter)]
        ?: throw IllegalArgumentException("Unsupported SN profile type")
    val bytes = SnPayload.decode(body.substringAfter(delimiter), delimiter == '?')
    charge(bytes.size)
    return KryoConverters.deserializeShare(schema.newBean(), bytes, schema.maxVersion).also(AutoSelectAdmission::checkPortable)
}

fun AbstractBean.toUniversalLink(): String = toUniversalLinkBounded {}

internal fun AbstractBean.toUniversalLinkBounded(charge: (Int) -> Unit): String {
    val type = TypeMap.reversed[ProxyEntity().putBean(this).type]
        ?: throw IllegalArgumentException("Profile has no portable SN link")
    val schema = SnProfileSchema.entries[type]
        ?: throw IllegalArgumentException("Profile has no portable SN schema")
    val bytes = KryoConverters.serialize(this)
    charge(bytes.size)
    // Guard against serializer/registry drift: never emit an unreadable
    // future version from the current build.
    require(bytes.size >= 4) { "Invalid serialized SN profile" }
    val input = com.esotericsoftware.kryo.io.ByteBufferInput(bytes)
    try {
        val version = input.readInt()
        // WireGuard intentionally retains v12 for profiles without an S14 strategy.
        val expectedVersion = if (this is WireGuardBean && wgTcpByeDpiStrategy.isNullOrEmpty()) 12 else schema.maxVersion
        require(version == expectedVersion) { "SN serialization schema mismatch" }
    } finally {
        input.close()
    }
    return "sn://$type?" + SnPayload.encode(bytes)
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
