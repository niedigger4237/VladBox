@file:Suppress("SpellCheckingInspection")

package com.niefigger.hub.util.network

import com.niefigger.hub.BuildConfig
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.utils.V2RayNgCompat
import okhttp3.HttpUrl
import java.net.InetSocketAddress
import java.net.Socket

fun linkBuilder() = HttpUrl.Builder().scheme("https")

fun HttpUrl.Builder.toLink(scheme: String, appendDefaultPort: Boolean = true): String {
    val url = build()
    val tail = url.toString().substringAfter("://")
    if (!appendDefaultPort || url.port != HttpUrl.defaultPort(url.scheme)) return "$scheme://$tail"
    // OkHttp omits its default port. Insert it into the authority only;
    // never replace matching text inside credentials, path or query.
    val end = tail.indexOf('/')
    return "$scheme://" + tail.substring(0, end) + ":${url.port}" + tail.substring(end)
}

fun String.isIpAddress(): Boolean {
    return V2RayNgCompat.isIpv4Address(this) || V2RayNgCompat.isIpv6Address(this)
}

fun String.isIpAddressV6(): Boolean {
    return V2RayNgCompat.isIpv6Address(this)
}

// [2001:4860:4860::8888] -> 2001:4860:4860::8888
fun String.unwrapIPV6Host(): String {
    if (startsWith("[") && endsWith("]")) {
        return substring(1, length - 1).unwrapIPV6Host()
    }
    return this
}

// [2001:4860:4860::8888] or 2001:4860:4860::8888 -> [2001:4860:4860::8888]
fun String.wrapIPV6Host(): String {
    val unwrapped = this.unwrapIPV6Host()
    if (unwrapped.isIpAddressV6()) {
        return "[$unwrapped]"
    } else {
        return this
    }
}

fun AbstractBean.wrapUri(): String {
    return "${finalAddress.wrapIPV6Host()}:$finalPort"
}

fun mkPort(): Int {
    val socket = Socket()
    socket.reuseAddress = true
    socket.bind(InetSocketAddress(0))
    val port = socket.localPort
    socket.close()
    return port
}

const val USER_AGENT = "NieFiggerHub/Android/" + BuildConfig.VERSION_NAME + " (Prefer ClashMeta Format)"
