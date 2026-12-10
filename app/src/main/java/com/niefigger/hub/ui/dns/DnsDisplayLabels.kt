package com.niefigger.hub.ui.dns

import android.content.Context
import com.niefigger.hub.R

internal fun Context.dnsTargetLabel(tag: String): String {
    return getString(when (tag) {
        "" -> R.string.dns_target_automatic
        "dns-local" -> R.string.dns_target_system
        "dns-direct" -> R.string.dns_target_direct
        "dns-remote" -> R.string.dns_target_remote
        "dns-bootstrap" -> R.string.dns_target_bootstrap
        "block" -> R.string.dns_target_block
        else -> return tag
    })
}

internal fun Context.logicalModeLabel(mode: String): String {
    return getString(when (mode) {
        "" -> R.string.routing_logic_default
        "and" -> R.string.routing_logic_and
        "or" -> R.string.routing_logic_or
        "not" -> R.string.routing_logic_not
        else -> return mode
    })
}
