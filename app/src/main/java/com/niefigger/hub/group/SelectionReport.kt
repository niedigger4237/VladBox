package com.niefigger.hub.group

import com.niefigger.hub.R
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.subscription.refresh.SubscriptionRefreshPolicy
import com.niefigger.hub.util.android.app

/** Scalars only. No exception messages, profile labels, server addresses or subscription credentials. */
internal class SelectionReport(defaults: SelectionDefaults, source: ProxyGroup, prepared: SubscriptionRefreshPolicy.Prepared) {
    private val global = defaults.mode
    private val policy = defaults.effective(requireNotNull(source.subscription))
    private val incompatible = source.isSelector || source.frontProxy > 0 || source.landingProxy > 0
    private val received = prepared.beans.size
    private val providers = prepared.beans.count { it is AutoSelectBean }
    private val overrides = prepared.beans.count { SubscriptionSelection.localTransport(it) && !SubscriptionSelection.local(it) }
    var previousLocal = 0
    var userReplacement: Pair<Long, Int>? = null
    var existing: Long? = null
    var recovered = false
    var invalid = false
    var active = false
    var failure: SelectionFailure? = null

    private fun mode(value: Int) = when (value) {
        SelectionDefaults.AUTO -> "AUTOMATIC"
        SelectionDefaults.ALWAYS -> "ALWAYS"
        SelectionDefaults.EXPLICIT -> "EXPLICIT"
        else -> "DISABLED"
    }

    private fun result(r: RawUpdater.Receipt) = when {
        failure != null -> failure!!.name
        r.result != null -> "CREATED"
        policy.mode == SelectionDefaults.OFF -> "POLICY_DISABLED"
        incompatible -> "SOURCE_INCOMPATIBLE"
        recovered -> "RECOVERED"
        existing != null -> "EXISTING"
        r.decision.provider && policy.mode != SelectionDefaults.EXPLICIT -> "PROVIDER_PRESENT"
        r.decision.compatible < 2 -> "INSUFFICIENT_MEMBERS"
        r.decision.compatible > UserAutoSelect.MAX_MEMBERS -> "MEMBER_LIMIT"
        else -> "NO_LOOPBACK"
    }

    private fun cleanup(r: RawUpdater.Receipt) = when {
        r.decision.locals + previousLocal + overrides == 0 -> "NO_LOOPBACK"
        !policy.clean -> "CLEANUP_DISABLED"
        incompatible -> "SOURCE_INCOMPATIBLE"
        r.retained > 0 && active -> "ACTIVE_SERVICE"
        r.retained > 0 -> "PROTECTED_DEPENDENCY"
        overrides > 0 -> "LOCAL_OVERRIDE"
        r.excluded + r.removed > 0 -> "OK"
        r.fallback && failure != SelectionFailure.NO_USABLE_REPLACEMENT -> "TRANSACTION_ROLLBACK"
        else -> "NO_USABLE_REPLACEMENT"
    }

    fun summary(sourceId: Long, r: RawUpdater.Receipt): String {
        val d = r.decision
        val cleanup = cleanup(r)
        val membership = r.mutation.providerMembers.entries.joinToString(",", limit = 32) { "${it.key}:${it.value}" }
        return "Subscription selection sourceId=$sourceId globalMode=${mode(global)} effectiveMode=${mode(policy.mode)}" +
            " cleanupEnabled=${policy.clean} received=$received loopbackDetected=${d.locals} compatible=${d.compatible}" +
            " providerSelections=$providers existingGeneral=${existing != null} createRequested=${d.create}" +
            " creationResult=${result(r)} logicalId=${r.result?.profile?.id ?: existing ?: 0}" +
            " excluded=${r.excluded} removed=${r.removed} protected=${r.retained} cleanup=$cleanup" +
            " providerRowsAndCounts=[$membership] previousLocal=$previousLocal overrides=$overrides" +
            " userRowAndCount=${userReplacement?.let { "${it.first}:${it.second}" } ?: r.result?.let { "${it.profile?.id}:${it.count}" } ?: "none"}" +
            (if (invalid) " reference=GENERAL_REFERENCE_INVALID" else "") +
            (if (r.fallback) " firstAttempt=TRANSACTION_ROLLBACK" else "") + " transaction=COMMITTED"
    }

    fun notice(r: RawUpdater.Receipt): String? {
        val creation = when (result(r)) {
            "CREATED" -> app.getString(R.string.as_sub_created, r.excluded)
            "EXISTING", "RECOVERED", "NO_USABLE_REPLACEMENT" -> null
            "POLICY_DISABLED" -> app.getString(R.string.as_disabled)
            "SOURCE_INCOMPATIBLE" -> app.getString(R.string.as_incompatible)
            "PROVIDER_PRESENT" -> app.getString(R.string.as_provider)
            "INSUFFICIENT_MEMBERS" -> app.getString(R.string.as_insufficient, r.decision.compatible)
            "MEMBER_LIMIT" -> app.getString(R.string.asi_limit)
            "NO_LOOPBACK" -> app.getString(R.string.as_no_local)
            "RUNTIME_VALIDATION_FAILED" -> app.getString(R.string.as_runtime_failed)
            else -> app.getString(R.string.asi_failed)
        }
        val reason = when (cleanup(r)) {
            "ACTIVE_SERVICE" -> app.getString(R.string.as_deferred)
            "PROTECTED_DEPENDENCY" -> app.getString(R.string.as_sub_protected, r.retained)
            "LOCAL_OVERRIDE" -> app.getString(R.string.as_override_kept)
            "CLEANUP_DISABLED" -> app.getString(R.string.as_keep_local)
            "NO_USABLE_REPLACEMENT" -> app.getString(R.string.as_missing_replacement)
            "SOURCE_INCOMPATIBLE" -> if (incompatible && result(r) != "SOURCE_INCOMPATIBLE")
                app.getString(R.string.as_incompatible) else null
            else -> null
        }
        val cleaned = when {
            r.removed > 0 -> app.getString(R.string.as_sub_cleaned, r.removed)
            r.excluded > 0 && r.result == null -> app.getString(R.string.as_sub_cleaned, r.excluded)
            else -> null
        }
        return listOfNotNull(creation, reason, cleaned).joinToString(" ").ifEmpty { null }
    }
}
