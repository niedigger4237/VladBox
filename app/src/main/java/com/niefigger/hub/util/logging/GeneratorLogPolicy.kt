package com.niefigger.hub.util.logging

/** Stable source tags only; never classify arbitrary endpoint or message substrings. */
internal object GeneratorLogPolicy {
    enum class Source { WARP, PROTON }
    enum class Level(val label: String) { INFO("Info"), WARNING("Warning"), ERROR("Error") }
    enum class Filter { ALL, WARP, MASQUE, PROTON, HANDSHAKE, OTHER }
    private val hd5 = Regex("""(?:^|\s)HD5 stage=(?:HELPER_CONNECT|HELPER_READY|TEMPORARY_H2_READY|H3_HANDSHAKE|H3_AUTHENTICATED|H3_CONNECT_IP|WARMUP_BEGIN|WARMUP_COMPLETE|DIRECT_SOCKET_READY|DIRECT_SOCKET_FAILED|MIGRATION_BLOCKED|MIGRATION_BEGIN|ADD_PATH_FAILED|ADD_PATH_OK|DIRECT_RX_CONFIRMED|MIGRATION_CONFIRMED|BOOTSTRAP_PROBE_OK|DIRECT_PROBE_OK|PADDED_PROBE_OK|DATA_PLANE_VERIFIED|TEMPORARY_H2_RELEASED|TEMPORARY_H2_CLEANUP|RELEASE_FAILED|DIRECT_ACTIVE|RECONNECT|NETWORK_CHANGED|TIMEOUT|FAILED|CLOSED) ms=\d{1,16} total_ms=\d{1,16} attempt=[012] reason=(?:OK|SETUP|POLICY|TLS|REOPEN|RESET|DATA_LOSS|CANCELLED|H2_CONNECT|DIRECT_SOCKET|H3_HANDSHAKE|H3_CONNECT|H3_EARLY_CONNECT|WARMUP|PATH_UNAVAILABLE|UNDERLAY_CHANGED|SESSION_CLOSED|ABORTED|PEER_MIGRATION_DISABLED|ADD_PATH_ROLE|ADD_PATH_CLOSED|ADD_PATH_CANCELLED|ADD_PATH_TIMEOUT|ADD_PATH_DENIED|ADD_PATH_INIT|PATH_RESPONSE|SWITCH|DNS_BUILD|BOOTSTRAP_PROBE|DIRECT_PROBE|PADDED_PROBE|RELEASE) helper=(?:WAITING|CONNECTING|TCP|H2|RELEASED) main=(?:WAITING|RESET|QUIC|MOVED|VERIFIED|CLOSED) via_tx=\d{1,16} via_rx=\d{1,16} direct_tx=\d{1,16} direct_rx=\d{1,16} max_rx=\d{1,5}(?: disable_active_migration=(?:true|false|UNKNOWN) cid_limit=\d{1,20} max_udp=\d{1,19} max_dgram=\d{1,19} idle_ms=\d{1,16} version=\d{1,10} datagrams=(?:true|false)(?: preferred_address=(?:true|false|UNKNOWN))?| socket=(?:CONNECTED|CLOSED|UNBOUND|WRONG_PEER) network=(?:STABLE|CHANGED|HOST))?(?: transport=(?:NEW|WARM|READY|INIT_FAILED))?$""")
    private val handshake = Regex("""(?:^|\s)HD3 stage=(?:WARP_CONNECT|WG_HANDSHAKE|WG_AUTHENTICATED|DIRECT_PROBE|SESSION_CONFIRMED|HELPER_SOCKET_RELEASED|MASQUE_TEARDOWN|DIRECT_ACTIVE|FAILED|CANCELLED|TIMEOUT|REKEY|NETWORK_CHANGED|CLOSED) stage_ms=\d{1,16}(?: total_ms=\d{1,16})?$""")
    private val socket = Regex("""(?:^|\s)HD3 socket=(?:OWNER|UNDERLAY|DUP|TYPE|BIND|PROTECT|RECHECK|CLOSE|READY) result=(?:OK|MISSING|CHANGED|INVALID|REJECTED|DENIED|IO|SYSTEM) errno=\d{1,4}$""")
    private fun socketEvent(line: String): String? =
        if ("HD3 socket=" in line) socket.find(line.trimEnd())?.value?.trim() else null

    fun handshakeStage(line: String): String? =
        when {
            "HD5 stage=" in line -> hd5.find(line.trimEnd())?.value?.trim()
            "HD3 stage=" in line -> handshake.find(line.trimEnd())?.value?.trim()
            else -> null
        }

    fun handshakeFailure(line: String): Boolean {
        socketEvent(line)?.let { return " result=OK " !in it }
        val event = handshakeStage(line) ?: return false
        if (event.startsWith("HD5 ")) return event.substringAfter("stage=").substringBefore(' ') in
            setOf("FAILED", "TIMEOUT", "NETWORK_CHANGED", "RELEASE_FAILED",
                "ADD_PATH_FAILED", "MIGRATION_BLOCKED", "DIRECT_SOCKET_FAILED", "TEMPORARY_H2_CLEANUP")
        return event.startsWith("HD3 stage=FAILED ") || event.startsWith("HD3 stage=TIMEOUT ") ||
            event.startsWith("HD3 stage=NETWORK_CHANGED ")
    }

    private val prefix = Regex("""^.{0,80}?\[(?:Debug|Info|Warning|Error)\] \[(WARP|Proton)\] """)
    fun source(line: String): Source? = when (prefix.find(line)?.groupValues?.get(1)) {
        "WARP" -> Source.WARP
        "Proton" -> Source.PROTON
        else -> null
    }
    fun matches(line: String, filter: Filter): Boolean = when (filter) {
        Filter.ALL -> true
        Filter.WARP -> source(line) == Source.WARP
        Filter.MASQUE -> source(line) == Source.WARP &&
            (" protocol=MASQUE " in line || " MASQUE_" in line)
        Filter.PROTON -> source(line) == Source.PROTON
        Filter.HANDSHAKE -> handshakeStage(line) != null || socketEvent(line) != null
        Filter.OTHER -> source(line) == null && handshakeStage(line) == null && socketEvent(line) == null
    }
    fun level(event: String): Level = when (event) {
        "FAILED", "FAILURE", "INVALID_SETTINGS", "WARP_REGISTER_FAILED", "WARP_FAILED", "PROTON_FAILED" -> Level.ERROR
        "MASQUE_TLS", "MASQUE_DNS", "MASQUE_CONNECTION", "MASQUE_CONNECT_IP", "MASQUE_HTTPS",
        "MASQUE_NETWORK_CHANGED", "MASQUE_CONFIG", "MASQUE_TIMEOUT", "MASQUE_EXHAUSTED",
        "CANCELLED", "PARTIAL_SUCCESS", "PREFLIGHT_UNAVAILABLE" -> Level.WARNING
        else -> Level.INFO
    }
    fun format(source: Source, event: String, detail: String): String {
        val tag = if (source == Source.WARP) "WARP" else "Proton"
        // Only producers' enum-derived lines enter this bridge, not raw exception or config text.
        require(event.matches(Regex("[A-Z_]+")) && detail.length <= 512 && '\n' !in detail && '\r' !in detail)
        return "[${level(event).label}] [$tag] $detail"
    }
}
