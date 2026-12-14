package com.niefigger.hub.fmt.internal

/** Only enum values cross the diagnostic boundary. Never attach JSON parser causes. */
internal enum class DefinitionProblem {
    UNSUPPORTED_STRATEGY, UNSUPPORTED_STRATEGY_SETTINGS, UNSUPPORTED_TRANSPORT,
    UNSUPPORTED_TRANSPORT_SETTINGS, UNSUPPORTED_OBSERVER, INCOMPLETE_MONITOR_COVERAGE,
    XHTTP_MODE, XHTTP_EXTRA, XHTTP_DOWNLOAD, XHTTP_TLS, XHTTP_NETWORK, XHTTP_RUNTIME, XHTTP_ADDRESS,
    INVALID_MEMBER_REFERENCE, INVALID_DEFINITION, FORMAT_MISMATCH, LIMIT_EXCEEDED;

    fun reject(): Nothing = throw DefinitionFailure(this)
}

internal class DefinitionFailure(val problem: DefinitionProblem) :
    IllegalArgumentException("Invalid or unsupported Auto Select definition")
