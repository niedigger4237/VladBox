package com.niefigger.hub.ui.dashboard

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.util.Locale

internal object DashboardProxyPolicy {
    data class Outcome(val delay: Int?, val historyKey: String)

    private val countryCodes = Locale.getISOCountries().toHashSet()

    data class Snapshot(val groups: List<DashboardProxyGroup>, val outcomes: Map<String, Outcome>)

    // Called on Dispatchers.Default with immutable inputs captured on Main.
    // Decode each outbound tag once even if several groups reference it.
    suspend fun snapshot(response: JSONObject, metadata: JSONObject, outcomes: Map<String, Outcome>): Snapshot {
        val context = currentCoroutineContext()
        val proxies = response.getJSONObject("proxies")
        val profiles = metadata.optJSONObject("profiles")
        val managedSelector = metadata.optBoolean("managedSelector")
        val nodesByTag = HashMap<String, DashboardProxyNode>()
        val groups = ArrayList<DashboardProxyGroup>()
        for (name in proxies.keys()) {
            context.ensureActive()
            val item = proxies.optJSONObject(name) ?: continue
            val all = item.optJSONArray("all") ?: continue
            val nodes = ArrayList<DashboardProxyNode>()
            val seen = HashSet<String>()
            for (index in 0 until all.length()) {
                context.ensureActive()
                val tag = all.getString(index)
                if (!seen.add(tag)) continue
                nodes += nodesByTag.getOrPut(tag) {
                    val nodeData = proxies.optJSONObject(tag)
                    val history = nodeData?.optJSONArray("history")
                    val last = history?.optJSONObject(history.length() - 1)
                    val delay = last?.optInt("delay")?.takeIf { it > 0 }
                    val key = last?.toString().orEmpty()
                    val profile = profiles?.optJSONObject(tag)
                    val label = profile?.optString("name")?.takeIf { it.isNotBlank() }
                    val protocol = profile?.optString("protocol")?.takeIf { it.isNotBlank() }
                        ?: nodeData?.optString("type")?.takeIf { it.isNotBlank() }
                    val country = sequenceOf(nodeData?.optString("countryCode"), nodeData?.optString("country"))
                        .filterNotNull().map { it.uppercase(Locale.ROOT) }.firstOrNull { it in countryCodes }
                    val outcome = outcomes[tag]?.takeIf { it.historyKey == key }
                    DashboardProxyNode(tag, if (outcome != null) outcome.delay else delay, countryCode = country,
                        displayName = label ?: tag, protocol = protocol, historyKey = key,
                        failed = outcome != null && outcome.delay == null)
                }
            }
            groups += DashboardProxyGroup(name, item.optString("type"), item.optString("now"), nodes,
                synthetic = name == "GLOBAL" && item.optString("type").equals("Fallback", true))
        }
        val retained = outcomes.filter { (tag, outcome) ->
            context.ensureActive()
            nodesByTag[tag]?.historyKey == outcome.historyKey
        }
        return Snapshot(groups.sortedBy { priority(it.name, it.synthetic, managedSelector) }, retained)
    }

    suspend fun applyTestResults(snapshot: Snapshot, tags: Set<String>, results: Map<String, Int>): Snapshot {
        val context = currentCoroutineContext()
        val updated = snapshot.outcomes.toMutableMap()
        val groups = snapshot.groups.map { group ->
            group.copy(nodes = group.nodes.map { node ->
                context.ensureActive()
                if (node.name !in tags) node else {
                    updated[node.name] = Outcome(results[node.name], node.historyKey)
                    node.copy(delay = results[node.name], failed = results[node.name] == null)
                }
            })
        }
        return Snapshot(groups, updated.toMap())
    }

    /** The synthetic GLOBAL overview is not an actual selector/failover. */
    fun priority(name: String, synthetic: Boolean, managedSelector: Boolean): Int =
        when {
            managedSelector && name == "proxy" && !synthetic -> 0
            !synthetic -> 1
            else -> 2
        }
}
