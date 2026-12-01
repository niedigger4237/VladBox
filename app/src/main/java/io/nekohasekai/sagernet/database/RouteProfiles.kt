package io.nekohasekai.sagernet.database

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.ManagedDnsRules
import com.google.gson.reflect.TypeToken
import io.nekohasekai.sagernet.SagerNet
import java.util.UUID

/**
 * Independent routing profiles. The selected profile lives in the existing rules table,
 * so the VPN engine and existing rule editor keep using the same active rules.
 * Inactive profiles are saved as JSON snapshots in app-private preferences.
 */
object RouteProfiles {
    data class Snapshot(
        val id: String,
        var name: String,
        var rules: List<RuleEntity>,
        var routeFinal: String,
        var dnsMain: String,
        var dnsRulesJson: String? = null
    )

    data class Backup(val selected: String, val profiles: List<Snapshot>)

    private val gson = Gson()

    internal fun encodeBackup(backup: Backup): String = gson.toJson(backup)

    internal fun decodeBackup(json: String): Backup {
        val root = JsonParser.parseString(json)
        require(root.isJsonObject) { "Invalid routing profiles backup" }
        val obj = root.asJsonObject
        val selected = obj.get("selected")
        val entries = obj.get("profiles")
        require(selected != null && selected.isJsonPrimitive && selected.asJsonPrimitive.isString &&
            entries != null && entries.isJsonArray && entries.asJsonArray.size() in 1..1024) {
            "Invalid routing profiles backup"
        }
        for (entry in entries.asJsonArray) {
            require(entry.isJsonObject) { "Invalid routing profile" }
            val item = entry.asJsonObject
            for (key in listOf("id", "name", "routeFinal", "dnsMain")) {
                val value = item.get(key)
                require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString &&
                    value.asString.isNotBlank()) { "Invalid routing profile field: $key" }
            }
            require(item.get("rules")?.isJsonArray == true &&
                item.getAsJsonArray("rules").all { it.isJsonObject }) { "Invalid routing profile rules" }
            val dns = item.get("dnsRulesJson")
            require(dns == null || dns.isJsonNull || dns.isJsonPrimitive && dns.asJsonPrimitive.isString) {
                "Invalid routing profile DNS rules"
            }
            ManagedDnsRules.decode(if (dns == null || dns.isJsonNull) "[]" else dns.asString)
        }
        val decoded = gson.fromJson(json, Backup::class.java)
        val ids = decoded.profiles.map { it.id }
        require(ids.distinct().size == ids.size && "default" in ids && decoded.selected in ids) {
            "Invalid selected routing profile or duplicate profile IDs"
        }
        for (item in decoded.profiles) {
            require(item.routeFinal in setOf("proxy", "direct") &&
                item.dnsMain in setOf("direct", "remote", "direct_only")) { "Invalid routing profile mode" }
            val nonzero = item.rules.map { it.id }.filter { it != 0L }
            require(nonzero.all { it > 0 } && nonzero.distinct().size == nonzero.size) {
                "Invalid routing rule IDs"
            }
        }
        return decoded
    }

    /** The active table is authoritative; the stored active snapshot may be stale. */
    @Synchronized
    fun backupSnapshot(): Backup {
        val selected = selectedId()
        val items = all().map { item ->
            if (item.id == selected) item.copy(
                rules = SagerDatabase.rulesDao.allRules(),
                routeFinal = DataStore.routeFinal,
                dnsMain = DataStore.dnsMain,
                dnsRulesJson = DataStore.activeDnsRulesJson
            ) else item
        }
        check(items.any { it.id == selected }) { "Current profile missing" }
        return Backup(selected, items)
    }

    /** Replace all routing profiles only for a validated full Rules backup.
     * Legacy active-only backups retain inactive profiles.
     */
    @Synchronized
    internal fun restoreBackup(backup: Backup) = io.nekohasekai.sagernet.bg.root.RootBootInputs.change {
        val validated = decodeBackup(encodeBackup(backup))
        val previous = backupSnapshot()
        val target = validated.profiles.first { it.id == validated.selected }
        fun applyActive(item: Snapshot) {
            SagerDatabase.instance.runInTransaction {
                SagerDatabase.rulesDao.reset()
                SagerDatabase.rulesDao.insert(item.rules.map { it.copy() })
            }
            io.nekohasekai.sagernet.database.preference.PublicDatabase.instance.runInTransaction {
                DataStore.routeFinal = item.routeFinal
                DataStore.dnsMain = item.dnsMain
                DataStore.activeDnsRulesJson = item.dnsRulesJson ?: "[]"
            }
        }
        try {
            applyActive(target)
            persist(validated.profiles, validated.selected)
        } catch (e: Exception) {
            runCatching {
                applyActive(previous.profiles.first { it.id == previous.selected })
                persist(previous.profiles, previous.selected)
            }.onFailure { e.addSuppressed(it) }
            throw e
        }
    }
    private val type = TypeToken.getParameterized(List::class.java, Snapshot::class.java).type
    private val prefs get() = SagerNet.application.getSharedPreferences("routing_profiles_v1", 0)

    @Synchronized
    fun all(): MutableList<Snapshot> {
        val saved = prefs.getString("profiles", null)
        if (saved != null) return gson.fromJson<MutableList<Snapshot>>(saved, type)
        val defaults = mutableListOf(Snapshot("default", "Default", emptyList(), "proxy", "remote"))
        persist(defaults, "default")
        return defaults
    }

    fun selectedId(): String = prefs.getString("selected", "default") ?: "default"

    private fun persist(items: List<Snapshot>, selected: String) {
        check(prefs.edit().putString("profiles", gson.toJson(items))
            .putString("selected", selected).commit()) { "Unable to save routing profiles" }
    }

    /** Save the active profile before switching; never modify another profile's rules. */
    @Synchronized
    fun select(id: String) {
        if (id == selectedId()) return
        val profiles = all()
        val current = profiles.firstOrNull { it.id == selectedId() } ?: error("Current profile missing")
        val target = profiles.firstOrNull { it.id == id } ?: error("Profile missing")
        if (id == "default") {
            target.rules.forEach { rule ->
                if (rule.name == "Analysis" &&
                    rule.domains == "domain:appcenter.ms\ndomain:firebase.io\ndomain:crashlytics.com") {
                    rule.domains = "appcenter.ms\nfirebase.io\ncrashlytics.com"
                }
            }
        }
        current.rules = SagerDatabase.rulesDao.allRules()
        current.routeFinal = DataStore.routeFinal
        current.dnsMain = DataStore.dnsMain
        current.dnsRulesJson = DataStore.activeDnsRulesJson
        val previousDnsRules = DataStore.activeDnsRulesJson
        val previousRules = current.rules
        val previousFinal = current.routeFinal
        val previousDns = current.dnsMain
        io.nekohasekai.sagernet.bg.root.RootBootInputs.change {
            try {
                SagerDatabase.instance.runInTransaction {
                    SagerDatabase.rulesDao.reset()
                    SagerDatabase.rulesDao.insert(target.rules.map { it.copy() })
                }
                DataStore.routeFinal = target.routeFinal
                DataStore.dnsMain = target.dnsMain
                DataStore.activeDnsRulesJson = target.dnsRulesJson ?: "[]"
                persist(profiles, id)
            } catch (e: Exception) {
                SagerDatabase.instance.runInTransaction {
                    SagerDatabase.rulesDao.reset()
                    SagerDatabase.rulesDao.insert(previousRules.map { it.copy() })
                }
                DataStore.routeFinal = previousFinal
                DataStore.dnsMain = previousDns
                DataStore.activeDnsRulesJson = previousDnsRules
                throw e
            }
        }
        SagerNet.reloadService()
    }

    @Synchronized
    fun create(name: String, copyActive: Boolean = false): String {
        require(name.isNotBlank()) { "Profile name cannot be empty" }
        val profiles = all()
        val id = UUID.randomUUID().toString()
        val rules = if (copyActive) SagerDatabase.rulesDao.allRules().map { it.copy(id = 0L) } else emptyList()
        profiles.add(Snapshot(id, name.trim(), rules, DataStore.routeFinal, DataStore.dnsMain,
            if (copyActive) DataStore.activeDnsRulesJson else "[]"))
        persist(profiles, selectedId())
        return id
    }

    @Synchronized
    fun rename(id: String, name: String) {
        require(name.isNotBlank())
        val profiles = all()
        profiles.first { it.id == id }.name = name.trim()
        persist(profiles, selectedId())
    }

    @Synchronized
    fun delete(id: String) {
        require(id != "default") { "Default profile cannot be deleted" }
        if (id == selectedId()) select("default")
        val profiles = all()
        check(profiles.removeAll { it.id == id }) { "Profile not found" }
        persist(profiles, selectedId())
    }

    @Synchronized
    fun saveActiveDnsRules(id: String, expected: String, updated: String) {
        check(id == selectedId()) { "Routing profile changed. Reopen DNS Rules." }
        check(expected == DataStore.activeDnsRulesJson) { "DNS rules changed. Reopen DNS Rules." }
        io.nekohasekai.sagernet.fmt.ManagedDnsRules.decode(updated)
        DataStore.activeDnsRulesJson = updated
        SagerNet.reloadService()
    }

    fun ruleCount(profile: Snapshot): Int =
        if (profile.id == selectedId()) SagerDatabase.rulesDao.allRules().size else profile.rules.size
}
