package com.niefigger.hub.fmt.v2ray

import com.niefigger.hub.util.encoding.Base64Codec

internal fun validateRealityMldsa65(value: String): String {
    val key = value.trim()
    if (key.isEmpty()) return ""
    require(key.length == 2603 && key.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) { "Invalid ML-DSA-65 public key" }
    val decoded = Base64Codec.decodeUrl(key)
    require(decoded.size == 1952 && Base64Codec.encodeUrlWithoutPadding(decoded) == key) { "Invalid ML-DSA-65 public key" }
    return key
}

internal fun isValidRealityMldsa65(value: String): Boolean =
    runCatching { validateRealityMldsa65(value) }.isSuccess
