package com.niefigger.hub.config.wireguard.proton

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Only allowlisted events and typed errors; never include raw messages or JSON. */
internal object ProtonDiagnostics {
    enum class Code { INVALID_CONFIG, CORE_CREATE, CORE_START, INVALID_EXIT, DNS, TLS, TIMEOUT, HTTP_STATUS, NETWORK, CANCELLED, NATIVE_FAILURE, PROCESS_FAILURE, INVALID_INPUT, UNKNOWN,
        HD_DNS, HD_PEER, HD_TRANSPORT, HD_STRUCTURE, HD_IMPORT, HD_GROUP, HD_CORE, HD_RUNTIME,
        HD_VPN, HD_CAPTURE, HD_ROUTING }
    class NativeFailure(val code: Code) : IllegalStateException(code.name)
    enum class Event { BEGIN, SOURCE_READY, WARP_REGISTER, WARP_REGISTERED, WARP_REUSED, WARP_REGISTER_FAILED, AWG_CACHE_RECHECK, CANDIDATE, PREPARED, WARP_TEST, WARP_OK, WARP_FAILED, PROTON_TEST, PROTON_OK, PROTON_FAILED, SELECTED, SUCCESS, PARTIAL_SUCCESS, FAILURE, CANCELLED }
    fun nativeCode(text: String?): Code = Code.entries.firstOrNull { it.name == text } ?: Code.NATIVE_FAILURE
    fun classify(error: Exception): Code = when (error) {
        is HandshakeIssue -> error.code
        is NativeFailure -> error.code
        is ProtonWarpProbe.Failure -> error.code
        is SocketTimeoutException -> Code.TIMEOUT
        is UnknownHostException -> Code.DNS
        is SSLException -> Code.TLS
        is IllegalArgumentException -> Code.INVALID_INPUT
        is java.io.IOException -> Code.NETWORK
        else -> Code.UNKNOWN
    }
    data class Entry(val event: Event, val code: Code? = null, val ms: Int? = null, val candidate: Int? = null,
                     val pooledCandidate: ProtonAwgSelection.Candidate? = null) {
        fun line(): String = buildString {
            append(event.name)
            code?.let { append(" code=").append(it.name) }
            ms?.takeIf { it in 1..30000 }?.let { append(" ms=").append(it) }
            candidate?.let { i -> ProtonAwgSelection.diagnosticCandidates.getOrNull(i)?.let {
                append(" preset=").append(i + 1).append(" ").append(it.endpoint).append(" ").append(it.strategyLabel)
            } }
            pooledCandidate?.takeIf(ProtonAwgSelection::isSupportedCandidate)?.let {
                append(" pool=").append(it.endpoint).append(" ").append(it.strategyLabel)
            }
        }
    }
}
