package com.niefigger.hub.bg.proto

import android.net.Uri
import org.json.JSONObject

/** A snapshot of possible routes. The outer Selector owns selection, Auto Select has no sticky "now". */
internal data class AutoSelectStatus(
    val strategy: String, val observer: String, val state: String,
    val members: List<Member>, val tcpPool: List<String>, val udpPool: List<String>,
) {
    data class Member(
        val tag: String, val outbound: String, val networks: List<String>, val state: String,
        val samples: Int, val failures: Int, val lastCheck: String?, // RFC3339Nano, preserve precision
        val delayMs: Long?, val deviationMs: Long?,
    )

    companion object {
        const val MAX_RESPONSE_CHARS = 2 * 1024 * 1024

        /** Same authenticated, bounded and cancellable client as the dashboard, including ROOT delivery. */
        suspend fun read(groupTag: String): AutoSelectStatus {
            require(groupTag.isNotBlank())
            return try {
                decode(clashRequest("proxies/" + Uri.encode(groupTag), readTimeoutMs = 2500))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                throw IllegalStateException("Auto Select status unavailable")
            }
        }

        fun decode(response: JSONObject): AutoSelectStatus = try {
            require(response.get("type") == "AutoSelect" && response.get("now") == "")
            val status = response.getJSONObject("auto_select")
            fun JSONObject.strings(key: String): List<String> {
                val array = getJSONArray(key)
                require(array.length() <= 1024)
                return (0 until array.length()).map { array.get(it) as String }.also {
                    require(it.size == it.distinct().size)
                }
            }
            fun JSONObject.count(key: String): Long {
                val n = get(key)
                require(n is Int || n is Long)
                return n.toString().toLong().also { require(it >= 0) }
            }
            val data = status.getJSONArray("members")
            require(data.length() in 1..1024)
            val members = (0 until data.length()).map { index ->
                with(data.getJSONObject(index)) {
                    val samples = count("samples")
                    val failures = count("failures")
                    require(failures <= samples && samples <= 1024)
                    Member(get("tag") as String, get("outbound") as String, strings("networks"),
                        get("state") as String, samples.toInt(), failures.toInt(),
                        opt("last_check") as String?, if (has("delay_ms")) count("delay_ms") else null,
                        if (has("deviation_ms")) count("deviation_ms") else null)
                }
            }
            require(members.map { it.outbound } == response.strings("all"))
            require(members.map { it.tag }.distinct().size == members.size)
            val byTag = members.associateBy { it.outbound }
            fun pool(network: String) = status.strings(network + "_pool").also { tags ->
                require(tags.all { network in byTag.getValue(it).networks })
            }
            AutoSelectStatus(status.get("strategy") as String, status.get("observer") as String,
                status.get("state") as String, members, pool("tcp"), pool("udp"))
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid Auto Select status")
        }
    }
}
