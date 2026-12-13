package com.niefigger.hub.ui.profile

import androidx.compose.runtime.*
import com.niefigger.hub.database.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal class SelectionCost(val target: UUID?, val pattern: String, val regex: Boolean, val value: String)

internal class AutoSelectDraft(val form: SelectionForm) {
    private val initial = form.details?.policy ?: SelectionImport().policy()
    private val load = JSONObject(initial.loadSettings)
    private val observer = JSONObject(initial.observerSettings)
    private val ping = observer.optJSONObject("pingConfig") ?: observer
    var name by mutableStateOf(form.name.ifBlank { "Auto Select" })
    var destination by mutableStateOf(form.destination)
    var strategy by mutableStateOf(initial.strategy)
    var monitor by mutableStateOf(initial.monitor)
    var automatic by mutableStateOf(initial.includeNew)
    var maxRtt by mutableStateOf(load.optString("maxRTT"))
    var expected by mutableStateOf(load.optString("expected"))
    var tolerance by mutableStateOf(load.optString("tolerance"))
    var baselines by mutableStateOf(load.optJSONArray("baselines")?.let { array ->
        (0 until array.length()).joinToString(", ") { array.getString(it) }
    }.orEmpty())
    val costs = mutableStateListOf<SelectionCost>()
    var url by mutableStateOf(ping.optString("destination", ping.optString("probeURL")))
    var interval by mutableStateOf(ping.optString("interval", ping.optString("probeInterval")))
    var timeout by mutableStateOf(ping.optString("timeout"))
    var parallel by mutableStateOf(ping.optString("parallelism"))
    var concurrent by mutableStateOf(ping.optBoolean("enableConcurrency"))
    var sampling by mutableStateOf(ping.optString("sampling"))
    var method by mutableStateOf(ping.optString("httpMethod"))
    var connectivity by mutableStateOf(ping.optString("connectivity"))
    var control by mutableStateOf(UserSelectionSnapshot.identity(ping.optString("connectivityOutbound")))
    var search by mutableStateOf("")
    var protocol by mutableStateOf("")
    val original = if (form.details?.source != null) form.details.members else emptyMap()
    val edits = mutableStateMapOf<UUID, SelectionEdit>()
    val candidates = form.lines.mapNotNull { it.candidate }.associateBy { it.uuid }
    val labels = form.lines.filter { it.candidate != null }.associate { it.candidate!!.uuid to it.title() }
    val visible = form.lines.mapNotNull { it.key }.toSet()
    init {
        load.optJSONArray("costs")?.let { array ->
            repeat(array.length()) { i ->
                val obj = array.getJSONObject(i)
                val match = obj.getString("match")
                val regex = obj.optBoolean("regexp")
                val target = if (regex) null else UserSelectionSnapshot.identity(match)
                costs.add(SelectionCost(target, if (target == null) match else "", regex, obj.optString("value")))
            }
        }
    }

    // Keep new round-robin entries in subscription order, independent of hash iteration.
    fun orderedEdits(): List<SelectionEdit> = (original.keys + candidates.keys).mapNotNull { edits[it] }

    fun selected(key: UUID): Boolean = when (edits[key]) {
        is SelectionEdit.Include, is SelectionEdit.Confirm -> true
        is SelectionEdit.Exclude, is SelectionEdit.Replace -> false
        else -> original[key] == UserMemberState.PRESENT ||
            edits.values.any { it is SelectionEdit.Replace && it.candidate.uuid == key &&
                original[it.original] != UserMemberState.EXCLUDED }
    }

    fun toggle(key: UUID, enabled: Boolean) {
        if (enabled == selected(key)) return
        val replacement = edits.entries.firstOrNull { (it.value as? SelectionEdit.Replace)?.candidate?.uuid == key }
        if (replacement != null) { edits.remove(replacement.key); return }
        when {
            !enabled && original[key] == UserMemberState.PRESENT -> edits[key] = SelectionEdit.Exclude(key)
            !enabled || original[key] == UserMemberState.PRESENT -> edits.remove(key)
            original[key] == UserMemberState.CHANGED -> edits[key] = SelectionEdit.Confirm(candidates.getValue(key))
            else -> edits[key] = SelectionEdit.Include(candidates.getValue(key))
        }
    }

    fun policy(): UserPolicy {
        val settings = JSONObject()
        if (strategy == UserStrategy.leastLoad) {
            if (maxRtt.isNotBlank()) settings.put("maxRTT", maxRtt.trim())
            if (expected.isNotBlank()) settings.put("expected", expected.trim().toInt())
            if (tolerance.isNotBlank()) settings.put("tolerance", tolerance.trim().toDouble())
            if (baselines.isNotBlank()) settings.put("baselines", JSONArray(baselines.split(',').map { it.trim() }))
            if (costs.isNotEmpty()) settings.put("costs", JSONArray().apply {
                for (cost in costs) {
                    val entry = JSONObject().put("match", cost.target?.toString() ?: cost.pattern)
                        .put("regexp", cost.regex)
                    if (cost.value.isNotBlank()) entry.put("value", cost.value.trim().toDouble())
                    put(entry)
                }
            })
        }
        val options = JSONObject()
        if (monitor != UserMonitor.NONE) {
            val burst = monitor == UserMonitor.BURST
            val fields = if (burst) JSONObject().also { options.put("pingConfig", it) } else options
            if (url.isNotBlank()) fields.put(if (burst) "destination" else "probeURL", url.trim())
            if (interval.isNotBlank()) fields.put(if (burst) "interval" else "probeInterval", interval.trim())
            if (timeout.isNotBlank()) fields.put("timeout", timeout.trim())
            if (parallel.isNotBlank()) fields.put("parallelism", parallel.trim().toInt())
            if (burst) {
                if (sampling.isNotBlank()) fields.put("sampling", sampling.trim().toInt())
                if (method.isNotBlank()) fields.put("httpMethod", method)
                if (connectivity.isNotBlank()) {
                    fields.put("connectivity", connectivity.trim())
                    fields.put("connectivityOutbound", requireNotNull(control).toString())
                }
            } else fields.put("enableConcurrency", concurrent)
        }
        return UserPolicy(strategy, monitor, options.toString(), settings.toString(), automatic)
    }
}

internal fun SelectionLine.title() = "#$id · $label"

internal enum class DraftIssue { NAME, SOURCE, DESTINATION, MEMBERS, CONTROL, OBSERVER, LOAD, LIMIT, PARALLEL, SAMPLES }

internal fun AutoSelectDraft.issue(): DraftIssue? {
    if (name.trim().length !in 1..128 || name.trim().any(Char::isISOControl)) return DraftIssue.NAME
    if (form.source == null) return DraftIssue.SOURCE
    if (destination == null) return DraftIssue.DESTINATION
    val tags = candidates.keys.filter(::selected).mapTo(hashSetOf()) { it.toString() }
    if (tags.isEmpty() && original.isEmpty()) return DraftIssue.MEMBERS
    if (tags.size > UserAutoSelect.MAX_MEMBERS) return DraftIssue.LIMIT
    if (monitor != UserMonitor.NONE && parallel.isNotBlank() && parallel.trim().toIntOrNull() !in 1..32)
        return DraftIssue.PARALLEL
    if (monitor == UserMonitor.BURST) {
        if (connectivity.isNotBlank() && control?.toString() !in tags) return DraftIssue.CONTROL
        val probes = if (sampling.isBlank()) 10 else sampling.trim().toIntOrNull()
        if (probes == null || probes !in 1..1024 || probes * tags.size > 65536) return DraftIssue.SAMPLES
    }
    val policy = try { policy() } catch (_: Exception) { return DraftIssue.LOAD }
    if (strategy == UserStrategy.leastLoad) {
        try { policy.copy(observerSettings = "{}", monitor = UserMonitor.OBSERVATORY).validate(tags) }
        catch (_: Exception) { return DraftIssue.LOAD }
    }
    return try { policy.validate(tags); null } catch (_: Exception) { DraftIssue.OBSERVER }
}
