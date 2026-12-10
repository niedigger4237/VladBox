package com.niefigger.hub.config.wireguard.validation

/** Validation of the subset of AmneziaWG parameters exported by WP Toolkit.
 * Limits for packet sizes/counts are application bounds, not protocol maxima. */
internal object ProtonAwgValidation {
    fun padding(value: String, field: String): String {
        val number = value.toIntOrNull()
        require(value.matches(Regex("[0-9]{1,5}")) && number != null && number in 0..65535) {
            "Invalid $field padding"
        }
        return number.toString()
    }

    fun header(value: String, field: String): LongRange {
        val parts = value.split('-')
        require(parts.size in 1..2 && parts.all { it.matches(Regex("[0-9]{1,10}")) }) {
            "Invalid $field header"
        }
        val numbers = parts.map { it.toLong() }
        require(numbers.all { it in 1L..4294967295L } && numbers.first() <= numbers.last()) {
            "Invalid $field header range"
        }
        return numbers.first()..numbers.last()
    }

    val paddingHeaderKeys = (1..4).map { "s$it" } + (1..4).map { "h$it" }

    /** Empty overrides keep source values (or standard WireGuard defaults). */
    fun paddingHeaders(overrides: Map<String, String>, source: Map<String, String> = emptyMap()): Map<String, String> {
        require(overrides.keys.all { it in paddingHeaderKeys }) { "Unknown padding/header field" }
        fun value(key: String, fallback: String) =
            overrides[key]?.trim().orEmpty().ifEmpty { source[key] ?: fallback }
        val result = linkedMapOf<String, String>()
        for (n in 1..4) result["s$n"] = padding(value("s$n", "0"), "S$n")
        val headers = (1..4).map { n -> header(value("h$n", n.toString()), "H$n") }
        for (i in headers.indices) for (j in i + 1 until headers.size) {
            require(headers[i].last < headers[j].first || headers[j].last < headers[i].first) {
                "H1-H4 header ranges must not overlap"
            }
        }
        headers.forEachIndexed { i, h ->
            result["h${i + 1}"] = if (h.first == h.last) h.first.toString() else "${h.first}-${h.last}"
        }
        return result
    }

    fun signature(value: String, field: String): String {
        val text = value.trim()
        require(text.isNotEmpty() && text.length <= 400000 && text.none { it.isISOControl() }) {
            "Invalid $field signature"
        }
        val tags = Regex("<(?:b 0x[0-9a-fA-F]+|r [0-9]+|rd [0-9]+|rc [0-9]+|t)>")
        var cursor = 0
        var size = 0L
        for (match in tags.findAll(text)) {
            require(text.substring(cursor, match.range.first).all { it == ' ' }) {
                "Invalid $field signature tag"
            }
            val tag = match.value
            val count = when {
                tag.startsWith("<b ") -> {
                    val hex = tag.substring(5, tag.length - 1)
                    require(hex.length % 2 == 0) { "$field requires complete hexadecimal bytes" }
                    hex.length.toLong() / 2
                }
                tag == "<t>" -> 4L
                else -> requireNotNull(tag.substringAfter(' ').dropLast(1).toLongOrNull()) {
                    "Invalid $field signature length"
                }
            }
            require(count in 1L..65535L && size + count <= 65535L) { "$field signature is too large" }
            size += count
            cursor = match.range.last + 1
        }
        require(size > 0 && text.substring(cursor).all { it == ' ' }) { "Invalid $field signature" }
        return text
    }

    fun staticHex(value: String): String {
        val signature = signature(value, "I1")
        val tags = Regex("<b 0x([0-9a-fA-F]+)>").findAll(signature).toList()
        require(tags.isNotEmpty() &&
            Regex("<b 0x[0-9a-fA-F]+>").replace(signature, "").isBlank()) {
            "Xray requires static hexadecimal I1 packets"
        }
        return tags.joinToString("") { it.groupValues[1] }
    }
}
