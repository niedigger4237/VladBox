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
                require(value.opt("type") != "auto_select") { ProxyEntity.AUTO_SELECT_NOT_READY }
                for (key in listOf("outbounds", "+outbounds", "outbounds+")) check(value.opt(key))
            }
        }
    }

    fun checkProfile(bean: AbstractBean) {
        require(bean !is AutoSelectBean) { ProxyEntity.AUTO_SELECT_NOT_READY }
        fun inspect(text: String?) {
            if (text.isNullOrBlank()) return
            check(runCatching { JSONTokener(text).nextValue() }.getOrNull())
        }
        if (bean is ConfigBean) inspect(bean.config)
        inspect(bean.customConfigJson)
        inspect(bean.customOutboundJson)
    }
}
