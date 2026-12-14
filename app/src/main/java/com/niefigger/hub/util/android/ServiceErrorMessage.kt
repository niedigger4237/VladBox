package com.niefigger.hub.util.android

import android.content.Context
import com.niefigger.hub.R

/** Translate recognized validation messages when shown to the user.
 * The caller retains the original details for diagnostics and unknown causes.
 */
internal fun Context.serviceErrorMessage(detail: String, fallback: String = detail): String {
    val resource = when (detail) {
        "no permitted public transport server address" -> R.string.as_xhttp_address
        "Use a network CIDR, including prefix length" -> R.string.tun_cidr_required
        "Invalid subnet prefix" -> R.string.tun_invalid_prefix
        "Invalid IPv6 literal" -> R.string.tun_invalid_ipv6_literal
        "Invalid IPv6 address" -> R.string.tun_invalid_ipv6_address
        "Enter the network address, not a host address" -> R.string.tun_network_address_required
        "Invalid CIDR" -> R.string.tun_invalid_cidr
        "No non-overlapping IPv4 TUN subnet found" -> R.string.tun_ipv4_unavailable
        "No non-overlapping IPv6 TUN subnet found" -> R.string.tun_ipv6_unavailable
        "No valid latency returned" -> R.string.latency_invalid_result
        "Unknown Bootstrap DNS preset" -> R.string.bootstrap_unknown_preset
        "Unknown Bootstrap DNS transport" -> R.string.bootstrap_unknown_transport
        "Unsupported Bootstrap DNS transport" -> R.string.bootstrap_unsupported_transport
        "Bootstrap DNS requires a literal IPv4 or IPv6 address" -> R.string.bootstrap_literal_required
        "Invalid Bootstrap DNS TLS server name" -> R.string.bootstrap_invalid_tls_name
        "Invalid routing mark" -> R.string.service_invalid_route_mark
        "Invalid WireGuard NAT behavior" -> R.string.service_invalid_wg_nat
        "Invalid WireGuard resource limits" -> R.string.service_invalid_wg_limits
        "Network strategy conflicts with interface or IP binding" -> R.string.service_network_binding_conflict
        "Invalid ROOT TUN downstream interface name" -> R.string.root_invalid_downstream_interface
        "Invalid ROOT ignored interface selector" -> R.string.root_invalid_interface_selector
        "Service Control requires at least one valid start condition" -> R.string.root_start_condition_required
        "ROOT TUN: cannot install Android hotspot forwarding exceptions" -> R.string.root_hotspot_exceptions_failed
        "Managed SOCKS helper inbound is missing" -> R.string.root_managed_socks_missing
        "IPv6 prefix must be /64 through /126" -> R.string.tun_ipv6_prefix_range
        "IPv4 prefix must be /24 through /30" -> R.string.tun_ipv4_prefix_range
        "Invalid IPv4 literal" -> R.string.tun_invalid_ipv4_literal
        "Use a private subnet (RFC1918 IPv4 or fd00::/8 IPv6)" -> R.string.tun_private_subnet_required
        else -> return subnetOverlapMessage(detail, fallback)
    }
    return getString(resource)
}

private fun Context.subnetOverlapMessage(detail: String, fallback: String): String {
    val ipv4 = "Manual IPv4 TUN subnet overlaps a connected network: "
    val ipv6 = "Manual IPv6 TUN subnet overlaps a connected network: "
    return when {
        detail.startsWith(ipv4) -> getString(R.string.tun_ipv4_overlap, detail.removePrefix(ipv4))
        detail.startsWith(ipv6) -> getString(R.string.tun_ipv6_overlap, detail.removePrefix(ipv6))
        else -> fallback
    }
}
