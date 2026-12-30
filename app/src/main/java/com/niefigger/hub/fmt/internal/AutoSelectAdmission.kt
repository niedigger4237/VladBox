package com.niefigger.hub.fmt.internal

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.config.ConfigBean
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Reject the entire native group before generic import can flatten its private member outbounds. */
internal object AutoSelectAdmission {
    fun check(value: Any?) {
        when (value) {
            is JSONArray -> for (i in 0 until value.length()) check(value.opt(i))
            is JSONObject -> {
                require(value.opt("type") !in setOf("auto_select", "user_auto_select")) { ProxyEntity.AUTO_SELECT_NOT_READY }
                for (key in value.keys()) check(value.opt(key))
            }
        }
    }

    fun checkProfile(bean: AbstractBean) {
        require(bean !is UserAutoSelectRef) { "Local selection cannot be imported" }
        if (bean is AutoSelectBean) {
            AutoSelectValidator.validate(bean)
            return
        }
        fun inspect(text: String?) {
            if (text.isNullOrBlank()) return
            // Opaque legacy share fields cannot supply an object to the JSON merger.
            if ('{' !in text && '[' !in text) return
            AutoSelectValidator.checkJson(text, envelope = true)
            val value = JSONTokener(text).nextValue()
            require(value is JSONObject)
            require(!com.niefigger.hub.fmt.v2ray.XrayBalancerPlan.hasDefinitions(value))
            check(value)
        }
        if (bean is ConfigBean) {
            inspect(bean.config)
            if (com.niefigger.hub.fmt.config.ProtonWarpProfile.recognizesText(bean.config)) {
                require(com.niefigger.hub.fmt.config.ProtonWarpProfile.isProfile(bean))
                require(!com.niefigger.hub.fmt.config.ProtonWarpProfile.isHandshake(bean))
                com.niefigger.hub.fmt.config.ProtonWarpProfile.export(bean)
            }
        }
        inspect(bean.customConfigJson)
        inspect(bean.customOutboundJson)
    }
}
