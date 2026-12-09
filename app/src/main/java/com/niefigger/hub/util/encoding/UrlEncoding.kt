package com.niefigger.hub.util.encoding

import com.niefigger.hub.utils.V2RayNgCompat
import java.net.URLEncoder

fun String.pathSafe(): String {
    // " " encoded as +
    return URLEncoder.encode(this, "UTF-8")
}

fun String.urlSafe(): String {
    return URLEncoder.encode(this, "UTF-8").replace("+", "%20")
}

fun String.unUrlSafe(): String {
    return V2RayNgCompat.urlDecode(this)
}
