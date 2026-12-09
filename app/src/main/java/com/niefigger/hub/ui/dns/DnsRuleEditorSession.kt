package com.niefigger.hub.ui.dns

import androidx.compose.runtime.mutableStateOf
import com.niefigger.hub.fmt.ManagedDnsRules
import com.niefigger.hub.fmt.ManagedDnsRules.Rule

/** In-process UI session; never stores rule text in a saved-instance Bundle. */
internal class DnsRuleEditorSession {
    val editorState = DnsRuleEditorState()
    val profileName = mutableStateOf("")
    val remote = mutableStateOf(false)
    val bootstrapAvailable = mutableStateOf(false)
    val installedSrs = mutableStateOf<List<String>>(emptyList())
    val installedGeoIp = mutableStateOf<List<String>>(listOf("geoip:private"))
    val routingSources = mutableStateOf<List<Pair<String, String>>>(emptyList())
    val copyPicker = mutableStateOf(false)
    val error = mutableStateOf<String?>(null)
    val deleting = mutableStateOf<Rule?>(null)
    val editor = mutableStateOf<DnsRuleDialogDraft?>(null)
    val ipWizard = mutableStateOf<DnsIpWizardDraft?>(null)

    fun canRetain(): Boolean = editorState.loaded != null && !editorState.busy

    fun openRule(baseline: DnsRuleEditorState.Loaded?, rule: Rule) {
        if (baseline == null || editorState.loaded !== baseline || editorState.busy) return
        editor.value = DnsRuleDialogDraft(baseline, rule)
    }

    fun clearDialogs() {
        editor.value = null
        deleting.value = null
        ipWizard.value = null
        copyPicker.value = false
    }
}

internal class DnsRuleDialogDraft(val baseline: DnsRuleEditorState.Loaded, val rule: Rule) {
    val name = mutableStateOf(rule.name)
    val domains = mutableStateOf(rule.domains)
    val selectedSrs = mutableStateOf(ManagedDnsRules.ruleSets(rule).toSet())
    val srsPicker = mutableStateOf(false)
    val queries = mutableStateOf(rule.queries)
    val match = mutableStateOf(rule.match)
    val target = mutableStateOf(rule.target)
    val operation = mutableStateOf(ManagedDnsRules.operation(rule))
    val logicalMode = mutableStateOf(rule.logicalMode.orEmpty())
    val responseFrom = mutableStateOf(ManagedDnsRules.responseId(rule))
    val responseCode = mutableStateOf(rule.responseCode.orEmpty())
    val responseIp = mutableStateOf(rule.responseIp.orEmpty())
    val responseCidrs = mutableStateOf(rule.responseCidrs.orEmpty())
    val responseSrs = mutableStateOf(ManagedDnsRules.responseRuleSets(rule).toSet())
    val geoIpPicker = mutableStateOf(false)
    val queryTimeout = mutableStateOf(rule.queryTimeout.orEmpty())
    val rewriteTtl = mutableStateOf(rule.rewriteTtl?.toString().orEmpty())
    val cacheMode = mutableStateOf(rule.cacheMode.orEmpty())
    val removeClientSubnet = mutableStateOf(rule.removeClientSubnet == true)
    val advanced = mutableStateOf(ManagedDnsRules.tuningSummary(rule).isNotEmpty())
    val error = mutableStateOf<String?>(null)
}

internal class DnsIpWizardDraft(
    val baseline: DnsRuleEditorState.Loaded, initial: String, matched: String,
) {
    val initialTarget = mutableStateOf(initial)
    val matchedTarget = mutableStateOf(matched)
    val error = mutableStateOf<String?>(null)
}
