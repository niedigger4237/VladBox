package com.niefigger.hub.util.encoding

import com.niefigger.hub.utils.Util

fun String.decodeBase64UrlSafe(): String {
    return String(Util.b64Decode(this))
}
