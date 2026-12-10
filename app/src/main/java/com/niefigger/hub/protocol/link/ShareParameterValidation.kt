package com.niefigger.hub.protocol.link

import okhttp3.HttpUrl

internal fun HttpUrl.requireSingleShareParameters(vararg keys: String) {
    for (key in keys) require(queryParameterValues(key).distinct().size <= 1) {
        "Conflicting share link parameter: $key"
    }
}

internal fun HttpUrl.shareBoolean(key: String): Boolean? {
    requireSingleShareParameters(key)
    return queryParameter(key)?.let {
        when (it.lowercase(java.util.Locale.ROOT)) {
            "1", "true" -> true
            "0", "false" -> false
            else -> throw IllegalArgumentException("Invalid share link flag: $key")
        }
    }
}

internal fun HttpUrl.shareNonNegativeInt(key: String): Int? {
    requireSingleShareParameters(key)
    return queryParameter(key)?.let {
        it.toIntOrNull()?.takeIf { n -> n >= 0 }
            ?: throw IllegalArgumentException("Invalid share link number: $key")
    }
}
