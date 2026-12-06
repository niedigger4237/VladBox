package com.niefigger.hub.bg.root

/** Pure ordered selector generation; intentionally retains the historical tether-specific filter. */
internal fun rootTetherSelectors(wifi: Boolean, usb: Boolean, bluetooth: Boolean, ethernet: Boolean, custom: String): List<String> {
    val l = LinkedHashSet<String>()
    if (wifi) l += listOf("wlan+", "ap+", "softap+")
    if (usb) l += listOf("rndis+", "usb+", "ncm+")
    if (bluetooth) l += listOf("bnep+", "bt-pan+")
    if (ethernet) l += "eth+"
    custom.split(',', '\n', ' ').map { it.trim() }.filter { it.isNotEmpty() }.forEach { l += it }
    return l.filter { Regex("[A-Za-z0-9_.\\-]+\\+?").matches(it) && it != "lo" }.take(32)
}
