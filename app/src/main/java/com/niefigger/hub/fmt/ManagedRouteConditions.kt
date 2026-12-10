package com.niefigger.hub.fmt

import com.niefigger.hub.config.routing.RouteConditionValidation
import com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions
import com.niefigger.hub.database.RuleEntity
import com.niefigger.hub.makeSingBoxRule
import com.niefigger.hub.util.listByLineOrComma

/** Populate typed traffic conditions and return the original domain match for DNS derivation. */
internal fun Rule_DefaultOptions.applyManagedRouteConditions(
    rule: RuleEntity, conditions: RouteConditionValidation.Conditions,
): List<String>? {
    var domainList: List<String>? = null
    if (rule.domains.isNotBlank()) {
        domainList = conditions.domains
        makeSingBoxRule(domainList, false)
    }
    if (rule.ip.isNotBlank()) {
        makeSingBoxRule(conditions.destinationIps, true)
    }

     if (rule.port.isNotBlank()) {
        port = conditions.destinationPorts.values.toMutableList()
        port_range = conditions.destinationPorts.ranges.toMutableList()
    }
    if (rule.sourcePort.isNotBlank()) {
        source_port = conditions.sourcePorts.values.toMutableList()
        source_port_range = conditions.sourcePorts.ranges.toMutableList()
    }
    if (rule.network.isNotBlank()) {
        network = listOf(rule.network)
    }
    if (rule.source.isNotBlank()) {
        source_ip_cidr = conditions.sourceIps
    }
    if (rule.protocol.isNotBlank()) {
        protocol = rule.protocol.listByLineOrComma()
    }
    return domainList
}
