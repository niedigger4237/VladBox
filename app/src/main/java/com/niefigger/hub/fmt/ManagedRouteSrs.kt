package com.niefigger.hub.fmt

import com.niefigger.hub.SingBoxOptions.Inbound
import com.niefigger.hub.SingBoxOptions.Inbound_TunOptions
import com.niefigger.hub.SingBoxOptions.RouteOptions
import com.niefigger.hub.SingBoxOptions.RuleSet

/** Register kernel bypass assets before deduplicating route SRS in first-occurrence order. */
internal fun finalizeManagedRouteSrs(
    route: RouteOptions, inbounds: List<Inbound>, isRootTun: Boolean,
    registerRuleSets: (List<String>, MutableList<RuleSet>) -> Unit,
) {
    // ROOT TUN kernel bypass must register its SRS even when no ordinary route rule uses it.
    if (isRootTun) {
        val tags = inbounds.filterIsInstance<Inbound_TunOptions>().flatMap { it.route_exclude_address_set.orEmpty() }
        if (tags.isNotEmpty()) registerRuleSets(tags.distinct(), route.rule_set)
    }

    // Deduplicate by tag, keeping the first registration.
    if (route.rule_set != null) {
        route.rule_set = route.rule_set.distinctBy { it.tag }
    }
}
