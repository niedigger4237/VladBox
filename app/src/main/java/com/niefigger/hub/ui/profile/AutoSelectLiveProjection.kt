package com.niefigger.hub.ui.profile

import com.niefigger.hub.bg.proto.AutoSelectStatus
import org.json.JSONObject

/** Internal identity only; never render the provider's tags or digest. */
internal class AutoSelectLiveIdentity(
    val profileId: Long,
    private val digest: String,
    private val tags: List<String>,
    private val strategy: String,
    private val observer: String,
) {
    override fun toString() = "AutoSelectLiveIdentity(redacted)"

    fun groupTag(metadata: String): String? = runCatching {
        require(metadata.length <= 160_000 && profileId > 0)
        val value = JSONObject(metadata).getJSONObject("activeAutoSelect")
        require(value.getLong("profileId") == profileId && value.getString("definitionDigest") == digest)
        value.getString("tag").also { require(it.isNotBlank() && it.length <= 1024 && it.none(Char::isISOControl)) }
    }.getOrNull()

    fun project(status: AutoSelectStatus): AutoSelectLiveFrame? {
        if (status.strategy != strategy || status.observer != observer ||
            status.members.map { it.tag } != tags ||
            status.state !in setOf("running", "paused", "inactive")) return null
        val running = status.state == "running"
        val tcp = if (running) status.tcpPool.toSet() else emptySet()
        val udp = if (running) status.udpPool.toSet() else emptySet()
        return AutoSelectLiveFrame(status.state, tcp.size, udp.size, status.members.map { member ->
            val state = if (!running) status.state else member.state.takeIf {
                it in setOf("pending", "available", "unavailable", "expired", "unmonitored")
            } ?: return null
            val measured = state == "available"
            AutoSelectLiveMember(state, if (measured) member.delayMs else null,
                if (measured) member.deviationMs else null,
                if (running && state in setOf("available", "unavailable")) member.samples else 0,
                if (running && state in setOf("available", "unavailable")) member.failures else 0,
                member.lastCheck?.takeIf { running && it.matches(timestamp) },
                member.outbound in tcp, member.outbound in udp)
        })
    }

    companion object {
        private val timestamp = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})")
    }
}

internal data class AutoSelectLiveFrame(
    val state: String, val tcpCount: Int, val udpCount: Int, val members: List<AutoSelectLiveMember>,
)

internal data class AutoSelectLiveMember(
    val state: String, val delayMs: Long?, val deviationMs: Long?, val samples: Int,
    val failures: Int, val lastCheck: String?, val tcp: Boolean, val udp: Boolean,
)
