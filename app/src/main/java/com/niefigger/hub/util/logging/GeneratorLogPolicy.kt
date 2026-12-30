package com.niefigger.hub.util.logging

/** Stable source tags only; never classify arbitrary endpoint or message substrings. */
internal object GeneratorLogPolicy {
    enum class Source { WARP, PROTON }
    enum class Level(val label: String) { INFO("Info"), WARNING("Warning"), ERROR("Error") }
    enum class Filter { ALL, WARP, MASQUE, PROTON, HANDSHAKE, OTHER }
    private val handshake = Regex("""(?:^|\s)HD3 stage=(?:WARP_CONNECT|WG_HANDSHAKE|WG_AUTHENTICATED|DIRECT_PROBE|SESSION_CONFIRMED|HELPER_SOCKET_RELEASED|MASQUE_TEARDOWN|DIRECT_ACTIVE|FAILED|CANCELLED|TIMEOUT|REKEY|NETWORK_CHANGED|CLOSED) stage_ms=\d{1,16}(?: total_ms=\d{1,16})?$""")
    private val socket = Regex("""(?:^|\s)HD3 socket=(?:OWNER|UNDERLAY|DUP|TYPE|BIND|PROTECT|RECHECK|CLOSE|READY) result=(?:OK|MISSING|CHANGED|INVALID|REJECTED|DENIED|IO|SYSTEM) errno=\d{1,4}$""")
    private fun socketEvent(line: String): String? =
        if ("HD3 socket=" in line) socket.find(line.trimEnd())?.value?.trim() else null

    fun handshakeStage(line: String): String? =
        if ("HD3 stage=" in line) handshake.find(line.trimEnd())?.value?.trim() else null

    fun handshakeFailure(line: String): Boolean {
        socketEvent(line)?.let { return " result=OK " !in it }
        val event = handshakeStage(line) ?: return false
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
