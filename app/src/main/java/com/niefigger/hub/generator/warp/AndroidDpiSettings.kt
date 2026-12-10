package com.niefigger.hub.generator.warp

import android.content.Context
import org.json.JSONArray
import com.niefigger.hub.generator.warp.DpiStrategyCatalog.Settings

internal object AndroidDpiSettings {
    private var revision = 0L
    @Synchronized fun revision(): Long = revision
    // APK assets cannot change within this process. Keep only the bundled
    // catalog, never a Context or the user's mutable settings.
    private var bundled: List<DpiStrategySelector.Strategy>? = null

    @Synchronized
    fun imported(context: Context): List<DpiStrategySelector.Strategy> =
        bundled ?: DpiStrategyCatalog.imported(
            context.assets.open("generator/byedpi-manager/strategies.tsv").bufferedReader().use { it.readText() }
        ).also { bundled = it }

    private fun prefs(context: Context) =
        context.getSharedPreferences("warp_dpi", Context.MODE_PRIVATE)

    fun settings(context: Context): Settings {
        val p = prefs(context).all
        val array = (p["custom"] as? String)?.let { raw ->
            runCatching { JSONArray(raw) }.getOrNull()
        }
        val custom = DpiSettingsCodec.decodeCustom(array)
        return Settings(
            ((p["timeout"] as? Int) ?: 6).coerceIn(1, 120),
            custom,
            (p["remember_successful"] as? Boolean) ?: true,
            (p["disabled"] as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
        )
    }

    @Synchronized
    fun save(context: Context, updated: Settings, forget: Boolean = false) {
        require(updated.timeout in 1..120)
        val prefs = prefs(context)
        val previous = settings(context)
        val preferred = preferred(context, previous)
        val array = DpiSettingsCodec.encodeCustom(updated.custom)
        val edit = prefs.edit().putInt("timeout", updated.timeout).putString("custom", array.toString())
            .putBoolean("remember_successful", updated.rememberSuccessful)
            .putStringSet("disabled", updated.disabled)
        if (forget || !updated.rememberSuccessful ||
            !DpiStrategyCatalog.retainPreferred(preferred, previous, updated)
        ) edit.remove("strategy").remove("strategy_fingerprint")
        edit.apply()
        if (forget || updated != previous) revision++
    }

    fun available(context: Context, settings: Settings) =
        DpiStrategyCatalog.available(imported(context), settings)

    @Synchronized
    fun preferred(context: Context, settings: Settings): String? {
        if (!settings.rememberSuccessful) return null
        val p = prefs(context).all
        return DpiStrategyCatalog.preferred(p["strategy"] as? String,
            p["strategy_fingerprint"] as? String, available(context, settings))
    }

    @Synchronized
    fun remember(context: Context, match: DpiStrategySelector.Match, expectedRevision: Long) {
        if (revision != expectedRevision) return
        val current = settings(context)
        if (!current.rememberSuccessful || available(context, current).none {
                it.id == match.strategy.id && it.arguments == match.strategy.arguments
            }) return
        prefs(context).edit().putString("strategy", match.strategy.id)
            .putString("strategy_fingerprint", DpiStrategyCatalog.fingerprint(match.strategy)).apply()
    }

    @Synchronized
    fun forgetFailed(context: Context, match: DpiStrategySelector.Match, expectedRevision: Long) {
        if (revision != expectedRevision) return
        val p = prefs(context)
        val snapshot = p.all
        if (snapshot["strategy"] == match.strategy.id &&
            snapshot["strategy_fingerprint"] == DpiStrategyCatalog.fingerprint(match.strategy)) {
            p.edit().remove("strategy").remove("strategy_fingerprint").apply()
        }
    }
}
