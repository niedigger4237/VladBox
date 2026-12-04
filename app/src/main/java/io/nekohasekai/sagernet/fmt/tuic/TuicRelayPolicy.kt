package io.nekohasekai.sagernet.fmt.tuic

/** TUIC core rejects udp_over_stream with any explicit udp_relay_mode.
 * Keep Native in the editor, but emit only the stream flag when selected. */
internal fun tuicRelayOptions(mode: String?, overStream: Boolean): Map<String, Any> {
    if (overStream) {
        require(mode != "quic") { "UDP over stream requires native relay mode" }
        return mapOf("udp_over_stream" to true)
    }
    return if (mode in listOf("native", "quic")) mapOf("udp_relay_mode" to requireNotNull(mode))
    else emptyMap()
}
