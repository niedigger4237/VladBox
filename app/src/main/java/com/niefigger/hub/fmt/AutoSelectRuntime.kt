package com.niefigger.hub.fmt

import com.niefigger.hub.SingBoxOptions.SingBoxOption
import com.niefigger.hub.config.dns.ServerResolverPolicy
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator

/** One logical profile, one counter and one native group in the existing core. */
internal object AutoSelectRuntime {
    data class Generated(val outbounds: List<SingBoxOption>, val ingress: List<AbstractBean>)

    fun checkTopology(entity: ProxyEntity, hops: List<ProxyEntity>) {
        if (entity.isAutoGroup() || hops.any { it.isAutoGroup() }) {
            require(entity.isAutoGroup() && hops.singleOrNull()?.id == entity.id &&
                hops.single().isAutoGroup()) {
                "Auto Select cannot be used in a Proxy Chain or with front/landing proxies"
            }
        }
    }

    fun generate(
        bean: AutoSelectBean, id: Long, groupTag: String, reserved: MutableList<String>,
        forTest: Boolean, forExport: Boolean, domainStrategy: String,
    ): Generated = AutoSelectValidator.checked {
        require(groupTag.isNotBlank() && groupTag.none(Char::isISOControl))
        render(AutoSelectValidator.validate(bean), id, groupTag, reserved, forTest, forExport, domainStrategy)
    }

    fun render(
        plan: AutoSelectValidator.Plan, id: Long, groupTag: String, reserved: MutableList<String>,
        forTest: Boolean, forExport: Boolean, domainStrategy: String,
    ): Generated = AutoSelectValidator.checked {
        require(groupTag.isNotBlank() && groupTag.none(Char::isISOControl) && plan.members.isNotEmpty())
        val tags = linkedMapOf<String, String>()
        val occupied = reserved.toMutableSet().apply { add(groupTag) }
        val proxies = plan.members.mapIndexed { index, member ->
            val base = "nf-member-$id-${index + 1}"
            var tag = base
            var suffix = 1
            while (!occupied.add(tag)) tag = "$base-${suffix++}"
            reserved.add(tag)
            tags[member.tag] = tag
            val outbound = try {
                buildManagedProtocolOptions(member.proxy, forExport, strictTls = true)
            } catch (e: IllegalArgumentException) {
                if (member.capabilities.transport == "xhttp")
                    com.niefigger.hub.fmt.internal.DefinitionProblem.XHTTP_RUNTIME.reject()
                throw e
            }
            outbound.apply {
                _hack_config_map["tag"] = tag
                if (member.publicServerOnly) _hack_config_map["nf_public_server_only"] = true
                _hack_config_map["domain_resolver"] = ServerResolverPolicy.options(forTest, domainStrategy, null)
            }
        }
        val group = SingBoxOption().apply {
            _hack_config_map["type"] = "auto_select"
            _hack_config_map["tag"] = groupTag
            _hack_config_map["strategy"] = plan.algorithm.name
            _hack_config_map["members"] = tags.map { (original, runtime) ->
                mapOf("tag" to original, "outbound" to runtime)
            }
            plan.policy?.native()?.let { _hack_config_map["least_load"] = it }
            plan.weights?.let { _hack_config_map["weights"] = it.native() }
            plan.monitor.native()?.let { settings ->
                _hack_config_map["observer"] = settings.mapValues { (field, value) ->
                    if (field == "connectivity_outbound") tags.getValue(value as String) else value
                }
            }
        }
        // The first outbound remains the logical group even when route.final is omitted.
        Generated(listOf(group) + proxies, plan.members.map { it.proxy })
    }
}
