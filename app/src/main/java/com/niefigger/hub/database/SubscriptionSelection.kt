package com.niefigger.hub.database

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.subscription.http.SubscriptionPayloadShape
import com.niefigger.hub.util.android.app

internal data class SelectionDefaults(val mode: Int = AUTO, val clean: Boolean = true) {
    companion object {
        const val AUTO = 1
        const val ALWAYS = 2
        const val OFF = 3
        const val EXPLICIT = 4
        private const val KEY = "subscriptionSelectionV1"
        fun read(): SelectionDefaults {
            val raw = DataStore.configurationStore.getString(KEY)
            if (raw == null) {
                val old = app.getSharedPreferences("selection_import", 0)
                if (!old.contains("create")) return SelectionDefaults()
                // 7A.1 stored creation only. A remembered opt-in inherits the normal
                // guarded cleanup default. Keep refusals and explicit later settings.
                return if (old.getBoolean("create", false)) SelectionDefaults(ALWAYS)
                    else SelectionDefaults(OFF, false)
            }
            return SelectionDefaults(raw.substringBefore('/').toIntOrNull()?.takeIf { it in AUTO..OFF } ?: OFF,
                raw.substringAfter('/') == "1")
        }
    }

    fun save() = DataStore.configurationStore.putString(KEY, "$mode/" + if (clean) "1" else "0")

    fun effective(sub: SubscriptionBean) = SelectionDefaults(
        if (mode == OFF) OFF else sub.selectionMode.takeUnless { it == 0 } ?: mode,
        when (sub.loopbackMode) { 1 -> true; 2 -> false; else -> clean })
}

internal object SubscriptionSelection {
    // Restrict removal to plain, managed proxy transports. Never inspect inner JSON or tunnel destinations.
    fun localTransport(bean: AbstractBean): Boolean = when (bean) {
        is VMessBean, is com.niefigger.hub.fmt.trojan.TrojanBean,
        is com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean,
        is com.niefigger.hub.fmt.hysteria.HysteriaBean ->
            SubscriptionPayloadShape.isLoopback(bean.serverAddress.orEmpty())
        else -> false
    }

    fun local(bean: AbstractBean) = localTransport(bean) &&
        bean.customConfigJson.isNullOrBlank() && bean.customOutboundJson.isNullOrBlank()

    fun decide(source: ProxyGroup, beans: List<AbstractBean>, defaults: SelectionDefaults,
               previousLocal: Boolean = false, linked: Boolean = false): SelectionDecision {
        val sub = requireNotNull(source.subscription)
        val policy = defaults.effective(sub)
        val locals = beans.count(::local)
        val provider = beans.any { it is AutoSelectBean }
        val supported = !source.isSelector && source.frontProxy <= 0 && source.landingProxy <= 0
        val compatible = if (!supported) 0 else {
            val preview = if (source.id == 0L) source.copy(id = 1L) else source
            val rows = beans.mapIndexed { i, bean ->
                val id = i + 1L
                ProxyEntity(id = id, groupId = preview.id, uuid = java.util.UUID(0, id).toString()).putBean(bean)
            }
            UserSelectionSnapshot(preview, rows).automaticMembers(SelectionImport().policy()).size
        }
        val enabled = policy.mode != SelectionDefaults.OFF && supported
        val create = enabled && sub.generalSelection.isEmpty() &&
            (!provider || policy.mode == SelectionDefaults.EXPLICIT) &&
            (locals > 0 || previousLocal || policy.mode != SelectionDefaults.AUTO) && compatible in 2..UserAutoSelect.MAX_MEMBERS
        val requested = supported && policy.clean && (locals > 0 || previousLocal)
        // Only a self-contained, admitted group from this response may replace local
        // entries. An embedded loopback or unspecified endpoint is not a replacement.
        val providerReady = requested && beans.filterIsInstance<AutoSelectBean>().any { bean ->
            val plan = try { AutoSelectValidator.validate(bean) } catch (_: IllegalArgumentException) { return@any false }
            plan.members.all {
                val host = it.proxy.serverAddress
                !SubscriptionPayloadShape.isLoopback(host) && host !in setOf("0.0.0.0", "::")
            }
        }
        // Linked owners still have to resolve against the final rows before commit.
        val existing = linked || sub.generalSelection.isNotEmpty()
        return SelectionDecision(locals, compatible, provider, create,
            requested && (providerReady || create || existing), providerReady)
    }
}

internal data class SelectionDecision(val locals: Int, val compatible: Int, val provider: Boolean,
    val create: Boolean, val clean: Boolean, val providerReady: Boolean = false)

internal enum class SelectionFailure { OWNER_CREATION_FAILED, RUNTIME_VALIDATION_FAILED, NO_USABLE_REPLACEMENT }
internal class SelectionRetry(val reason: SelectionFailure) : RuntimeException()

internal data class SelectionOverride(val mode: Int, val cleanup: Int) {
    fun applyTo(sub: SubscriptionBean) {
        require(mode in 0..4 && cleanup in 0..2)
        sub.selectionMode = mode
        sub.loopbackMode = cleanup
    }
}
