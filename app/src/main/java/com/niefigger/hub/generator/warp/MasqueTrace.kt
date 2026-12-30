package com.niefigger.hub.generator.warp

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Scoped to a single candidate, so concurrent and exhaustive probes cannot exchange results. */
internal class MasqueTrace : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<MasqueTrace> {
        @Volatile var lastGeneratorCheck: String? = null
        private val phases = listOf("Outer", "TCP", "QUIC", "TLS", "HTTP", "CONNECT-IP", "Ready",
            "Attempt", "Setup", "TX", "RX", "DNS", "HTTPS")

        fun decode(wire: String): String? {
            if (wire.length !in 1..280) return null
            val fields = wire.split(',')
            if (fields.size != phases.size + 2 || fields[0] != "2" || fields[1] !in listOf("2", "3")) return null
            val text = StringBuilder("MASQUE H").append(fields[1])
            for ((index, phase) in phases.withIndex()) {
                val token = fields[index + 2]
                if (token.any { it !in '0'..'9' }) return null
                val ns = token.toLongOrNull() ?: return null
                if (ns > 0) text.append(" · ").append(phase).append(' ')
                    .append(if (ns < 1_000_000) "<1" else (ns / 1_000_000).toString()).append(" ms")
            }
            return text.toString()
        }
    }

    var summary: String? = null
        private set

    fun failure(snapshot: String) = MasqueFailure(
        if (decode(snapshot) != null) MasqueStage.HTTPS else MasqueStage.CONNECTION
    )

    var observedHttp: MasqueExporter.Http? = null
        private set

    fun accept(wire: String) {
        summary = decode(wire)
        observedHttp = summary?.let {
            if (wire.startsWith("2,2,")) MasqueExporter.Http.H2 else MasqueExporter.Http.H3
        }
    }
}
