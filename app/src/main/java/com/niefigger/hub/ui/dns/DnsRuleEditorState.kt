package com.niefigger.hub.ui.dns

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.niefigger.hub.fmt.ManagedDnsRules.Rule

/** Main-thread state for one loaded routing profile and its compare-and-save requests. */
internal class DnsRuleEditorState {
    class Loaded(val profileId: String, val source: String, rules: List<Rule>) {
        val rules = rules.toList()
    }

    class Save internal constructor(val baseline: Loaded, rules: List<Rule>) {
        val rules = rules.toList()
    }

    var loaded by mutableStateOf<Loaded?>(null)
        private set
    private var pending by mutableStateOf<Save?>(null)
    private var closed = false
    val busy: Boolean get() = pending != null

    fun load(profileId: String, source: String, rules: List<Rule>): Boolean {
        if (closed || loaded != null || busy) return false
        loaded = Loaded(profileId, source, rules)
        return true
    }

    fun begin(baseline: Loaded?, rules: List<Rule>): Save? {
        if (closed || baseline == null || loaded !== baseline || busy) return null
        return Save(baseline, rules).also { pending = it }
    }

    fun commit(request: Save, source: String): Boolean {
        if (closed || pending !== request || loaded !== request.baseline) return false
        loaded = Loaded(request.baseline.profileId, source, request.rules)
        return true
    }

    fun finish(request: Save): Boolean {
        if (pending !== request) return false
        pending = null
        return true
    }

    fun close() {
        closed = true
        pending = null
    }
}
