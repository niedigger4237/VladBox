package com.niefigger.hub.ui.generator.common

import android.content.Context
import com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection

/** Non-secret tool preferences, isolated from service reload and credential storage. */
internal data class GeneratorPreferences(
    val wg: Registration = Registration.AUTO,
    val masque: Registration = Registration.AUTO,
    val verify: Boolean = true,
    val proxy: Boolean = false,
    val auto: Boolean = true,
    val mode: ProtonAwgSelection.Mode = ProtonAwgSelection.Mode.ADAPTIVE,
    val reuse: Boolean = true,
    val warpHttp1Only: Boolean = true
) {
    enum class Registration { AUTO, DIRECT, LOCAL_PROXY, BYEDPI }
    fun normalized() = if (masque == Registration.BYEDPI) copy(masque = Registration.AUTO) else this
}

internal class GeneratorPreferenceStore(context: Context) {
    private val store = context.applicationContext.getSharedPreferences("generator_preferences_v1", Context.MODE_PRIVATE)
    private inline fun <reified E : Enum<E>> choice(key: String, default: E): E =
        enumValues<E>().firstOrNull { it.name == runCatching { store.getString(key, null) }.getOrNull() } ?: default
    private fun bool(key: String, default: Boolean) = runCatching { store.getBoolean(key, default) }.getOrDefault(default)
    fun read() = GeneratorPreferences(
        choice("wg", GeneratorPreferences.Registration.AUTO), choice("masque", GeneratorPreferences.Registration.AUTO),
        bool("verify", true), bool("proxy", false), bool("auto", true),
        choice("mode", ProtonAwgSelection.Mode.ADAPTIVE), bool("reuse", true), bool("warp_http1_only", true)
    ).normalized()
    // Separate non-secret consent flags; existing encrypted accounts migrate
    // using their presence only if no explicit consent flag exists.
    fun rememberAccount(masque: Boolean): Boolean? = runCatching {
        val key = if (masque) "remember_masque" else "remember_wg"
        if (store.contains(key)) store.getBoolean(key, false) else null
    }.getOrNull()
    fun saveRememberAccount(masque: Boolean, value: Boolean): Boolean = runCatching {
        store.edit().putBoolean(if (masque) "remember_masque" else "remember_wg", value).commit()
    }.getOrDefault(false)
    fun save(value: GeneratorPreferences): Boolean = runCatching {
        val p = value.normalized()
        store.edit().putString("wg", p.wg.name).putString("masque", p.masque.name)
            .putBoolean("verify", p.verify).putBoolean("proxy", p.proxy).putBoolean("auto", p.auto)
            .putString("mode", p.mode.name).putBoolean("reuse", p.reuse)
            .putBoolean("warp_http1_only", p.warpHttp1Only).commit()
    }.getOrDefault(false)
}
