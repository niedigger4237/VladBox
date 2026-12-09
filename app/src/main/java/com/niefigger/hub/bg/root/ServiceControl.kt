package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.logging.Logs

/** Native schema 7, shared by manual ROOT and boot publication. */
object ServiceControl {
    val WIFI_RULES = ServiceControlPolicyBuilder.WIFI_RULES
    private val s get() = DataStore.configurationStore
    private fun b(k: String) = s.getBoolean(k, false)
    private fun t(k: String) = s.getString(k) ?: ""

    fun enabled(): Boolean = b("scEnabled")

    fun monitorRequested(): Boolean = enabled() && b("scMonitorOnly")

    fun hasStartRule(config: JsonObject): Boolean = ServiceControlPolicyBuilder.hasStartRule(config)

    fun toJson(): JsonObject = buildJson(::b, ::t, android.os.Build.VERSION.SDK_INT) { Logs.w(it) }

    internal fun buildJson(b: (String) -> Boolean, t: (String) -> String, sdk: Int, warn: (String) -> Unit = {}): JsonObject =
        ServiceControlPolicyBuilder.buildJson(b, t, sdk, warn)
}
