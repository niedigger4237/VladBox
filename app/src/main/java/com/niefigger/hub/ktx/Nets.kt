@file:Suppress("SpellCheckingInspection")

package com.niefigger.hub.ktx

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.util.network.USER_AGENT as NETWORK_USER_AGENT
import com.niefigger.hub.util.network.isIpAddress as networkIsIpAddress
import com.niefigger.hub.util.network.isIpAddressV6 as networkIsIpAddressV6
import com.niefigger.hub.util.network.linkBuilder as networkLinkBuilder
import com.niefigger.hub.util.network.mkPort as networkMkPort
import com.niefigger.hub.util.network.toLink as networkToLink
import com.niefigger.hub.util.network.unwrapIPV6Host as networkUnwrapIPV6Host
import com.niefigger.hub.util.network.wrapIPV6Host as networkWrapIPV6Host
import com.niefigger.hub.util.network.wrapUri as networkWrapUri
import okhttp3.HttpUrl

// Temporary compatibility facade while network helper callers migrate.
fun linkBuilder() = networkLinkBuilder()

fun HttpUrl.Builder.toLink(scheme: String, appendDefaultPort: Boolean = true): String =
    this.networkToLink(scheme, appendDefaultPort)

fun String.isIpAddress(): Boolean = this.networkIsIpAddress()

fun String.isIpAddressV6(): Boolean = this.networkIsIpAddressV6()

fun String.unwrapIPV6Host(): String = this.networkUnwrapIPV6Host()

fun String.wrapIPV6Host(): String = this.networkWrapIPV6Host()

fun AbstractBean.wrapUri(): String = this.networkWrapUri()

fun mkPort(): Int = networkMkPort()

const val USER_AGENT = NETWORK_USER_AGENT
