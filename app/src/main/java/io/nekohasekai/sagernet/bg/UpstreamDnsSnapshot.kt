package io.nekohasekai.sagernet.bg

/** DNS settings can change on the same Android Network and interface.
 * Keep the resolver order: changing priority can change the answers.
 * Never log resolver addresses or the private DNS hostname.
 */
internal data class UpstreamDnsSnapshot(
    val servers: List<String>,
    val privateDnsActive: Boolean,
    val privateDnsName: String?
) {
    companion object {
        fun changed(previous: UpstreamDnsSnapshot?, current: UpstreamDnsSnapshot?): Boolean =
            previous != null && current != null && previous != current
    }
}
