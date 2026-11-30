package io.nekohasekai.sagernet.fmt.wireguard

/** Validation shared by the editor, INI import/export and the native endpoint builder.
 * Matches the pinned WireGuard-go UAPI's uint32 ranges and header cipher requirements.
 * CPS validation matches the pinned core's tag set, with stricter input and UDP size guards. */
object AwgValidation {
    private val rangePattern = Regex("[0-9]+(?:-[0-9]+)?")
    private val keyPattern = Regex("[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=")
    private fun range(raw: String): LongRange? {
        val value = raw.trim()
        if (!rangePattern.matches(value)) return null
        val first = value.substringBefore('-').toLongOrNull() ?: return null
        val last = value.substringAfter('-', value).toLongOrNull() ?: return null
        if (first !in 0L..4294967295L || last !in first..4294967295L) return null
        return first..last
    }

    // Conservative ordinary IPv4 UDP payload limit; not a path MTU guarantee.
    private const val MAX_CPS_PACKET_BYTES = 65507
    private val cpsHex = Regex("[0-9a-fA-F]+")
    private val cpsLength = Regex("\\+?[0-9]+")
    private val cpsWhitespace = Regex("\\s+")

    /** Each I1–I5 is a separate datagram. The pinned core supplies no source
     * payload to these tags, so d/ds contribute zero bytes. Preserve those
     * tags and zero-length arguments for compatibility with existing profiles.
     */
    private fun signatureError(raw: String, index: Int): String? {
        val name = "I$index"
        val value = raw.trim()
        if (value.isEmpty()) return null
        if ('\n' in value || '\r' in value) return "$name: signature must be single-line"
        var pos = 0
        var total = 0L
        while (pos < value.length) {
            if (value[pos].isWhitespace()) {
                pos++
                continue
            }
            if (value[pos] != '<') return "$name: unexpected text outside CPS tags"
            val end = value.indexOf('>', pos + 1)
            if (end < 0) return "$name: missing closing >"
            val body = value.substring(pos + 1, end).trim()
            if (body.isEmpty() || '<' in body) return "$name: invalid CPS tag"
            val parts = body.split(cpsWhitespace)
            val tag = parts[0]
            val bytes = when (tag) {
                "b" -> {
                    if (parts.size != 2) return "$name: b requires one HEX argument"
                    val hex = parts[1].removePrefix("0x")
                    if (hex.length % 2 != 0 || !cpsHex.matches(hex))
                        return "$name: b requires a nonempty, even-length HEX value"
                    (hex.length / 2).toLong()
                }
                "r", "rc", "rd", "dz" -> {
                    if (parts.size != 2 || !cpsLength.matches(parts[1]))
                        return "$name: $tag requires a nonnegative integer length"
                    val length = parts[1].toLongOrNull()
                        ?: return "$name: $tag length is too large"
                    if (length > MAX_CPS_PACKET_BYTES)
                        return "$name: $tag length exceeds $MAX_CPS_PACKET_BYTES bytes"
                    length
                }
                "t", "c", "d", "ds" -> {
                    if (parts.size != 1) return "$name: $tag does not take an argument"
                    if (tag == "t" || tag == "c") 4L else 0L
                }
                else -> return "$name: unknown CPS tag"
            }
            total += bytes
            if (total > MAX_CPS_PACKET_BYTES)
                return "$name: signature exceeds $MAX_CPS_PACKET_BYTES bytes"
            pos = end + 1
        }
        return null
    }

    fun error(junk: List<Int>, padding: List<Int>, headers: List<String>,
              ranges: Map<String, String>, hpk: String, signatures: List<String>): String? {
        if (junk.any { it < 0 }) return "Invalid AWG junk packet parameter"
        if (junk[1] > junk[2]) return "Jmin must not exceed Jmax"
        if (padding.any { it !in 0..65535 }) return "S1–S4 must be within 0..65535"
        val parsed = headers.mapIndexed { index, raw ->
            if (raw.isBlank()) (index + 1L)..(index + 1L)
            else range(raw) ?: return "Invalid H${index + 1} range"
        }
        for (i in parsed.indices) for (j in i + 1 until parsed.size) {
            if (parsed[i].first <= parsed[j].last && parsed[j].first <= parsed[i].last)
                return "H${i + 1} and H${j + 1} must not overlap"
        }
        for ((name, value) in ranges) {
            if (value.isNotBlank() && range(value) == null) return "Invalid $name range"
        }
        val key = hpk.trim()
        if (key.isNotEmpty()) {
            if (!keyPattern.matches(key)) return "Header protection key must contain 32 bytes in Base64"
            if (key != "A".repeat(43) + "=" && padding.any { it < 12 })
                return "Header protection requires S1–S4 of at least 12"
        }
        signatures.forEachIndexed { index, signature ->
            signatureError(signature, index + 1)?.let { return it }
        }
        return null
    }

    fun error(bean: WireGuardBean): String? = error(
        listOf(bean.awgJc, bean.awgJmin, bean.awgJmax),
        listOf(bean.awgS1, bean.awgS2, bean.awgS3, bean.awgS4),
        listOf(bean.awgH1, bean.awgH2, bean.awgH3, bean.awgH4),
        linkedMapOf("Content padding addition" to bean.awgCpa, "Rekey after time" to bean.awgRekeyAfter,
            "Rekey timeout" to bean.awgRekeyTimeout, "Reject after time" to bean.awgRejectAfter,
            "Keepalive timeout" to bean.awgKeepaliveTimeout, "Max handshake attempts" to bean.awgMaxHandshake),
        bean.awgHpk, listOf(bean.awgI1, bean.awgI2, bean.awgI3, bean.awgI4, bean.awgI5)
    )

    fun requireValid(bean: WireGuardBean) {
        error(bean)?.let { throw IllegalArgumentException(it) }
    }
}
