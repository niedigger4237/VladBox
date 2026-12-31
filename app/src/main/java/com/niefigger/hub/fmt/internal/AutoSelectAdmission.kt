package com.niefigger.hub.fmt.internal

import com.niefigger.hub.config.wireguard.proton.HandshakeIssue
import com.niefigger.hub.config.wireguard.proton.ProtonHandshake
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import com.niefigger.hub.database.AutoSelectTopologyPolicy
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.fmt.config.ProtonWarpProfile
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.config.ConfigBean
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Reject the entire native group before generic import can flatten its private member outbounds. */
internal object AutoSelectAdmission {
    fun check(value: Any?) = inspectTree(value, true)

    private fun inspectTree(value: Any?, allowHandshake: Boolean) {
        when (value) {
            is JSONArray -> for (i in 0 until value.length()) inspectTree(value.opt(i), allowHandshake)
            is JSONObject -> {
                require(value.opt("type") !in setOf("auto_select", "user_auto_select")) { ProxyEntity.AUTO_SELECT_NOT_READY }
                if (!allowHandshake && (value.has(ProtonHandshake.KEY) || value.has(com.niefigger.hub.fmt.config.MasqueHandshake.KEY))) throw HandshakeIssue(Code.HD_STRUCTURE)
                for (key in value.keys()) inspectTree(value.opt(key), allowHandshake)
            }
        }
    }

    // Subscription, external chains and other callers without a destination stay restricted.
    fun checkProfile(bean: AbstractBean) = checkStored(bean, null)

    fun checkStored(bean: AbstractBean, group: ProxyGroup?) {
        checkPortable(bean)
        if (AutoSelectTopologyPolicy.handshake(bean)) AutoSelectTopologyPolicy.requireStandalone(group)
    }

    // Decoding a share link has no storage side effects. Recheck the group at insertion.
    fun checkPortable(bean: AbstractBean) {
        require(bean !is UserAutoSelectRef) { "Local selection cannot be imported" }
        if (bean is AutoSelectBean) {
            AutoSelectValidator.validate(bean)
            return
        }
        fun inspect(text: String?, profile: ConfigBean? = null) {
            if (text.isNullOrBlank()) return
            // Opaque legacy share fields cannot supply an object to the JSON merger.
            if ('{' !in text && '[' !in text) return
            AutoSelectValidator.checkJson(text, envelope = true)
            val value = JSONTokener(text).nextValue()
            require(value is JSONObject)
            require(!com.niefigger.hub.fmt.v2ray.XrayBalancerPlan.hasDefinitions(value))
            inspectTree(value, profile != null && com.niefigger.hub.fmt.config.ManagedHandshake.isHandshake(profile))
        }
        if (bean is ConfigBean) {
            inspect(bean.config, bean)
            if (com.niefigger.hub.fmt.config.MasqueHandshake.recognizesText(bean.config)) {
                HandshakeIssue.checked(Code.HD_STRUCTURE) { com.niefigger.hub.fmt.config.MasqueHandshake.export(bean) }
            } else if (ProtonWarpProfile.recognizesText(bean.config)) {
                require(ProtonWarpProfile.isProfile(bean))
                if (ProtonWarpProfile.isHandshake(bean)) {
                    HandshakeIssue.checked(Code.HD_STRUCTURE) { ProtonWarpProfile.export(bean) }
                } else ProtonWarpProfile.export(bean)
            }
        }
        inspect(bean.customConfigJson)
        inspect(bean.customOutboundJson)
    }
}
