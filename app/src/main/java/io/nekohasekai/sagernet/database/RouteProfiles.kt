package io.nekohasekai.sagernet.database

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.ManagedDnsRules
import com.google.gson.reflect.TypeToken
import io.nekohasekai.sagernet.SagerNet
import java.util.UUID
import java.io.File
import android.util.AtomicFile
import android.system.Os
import android.system.OsConstants

/**
 * Independent routing profiles. The selected profile lives in the existing rules table,
 * so the VPN engine and existing rule editor keep using the same active rules.
 * Inactive profiles are saved as one atomic app-private JSON snapshot.
 * A process-shared fence serializes changes with subscription deletion checks.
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
    fun backupSnapshot(): Backup = withDependencyFence {
        val snapshot = readSnapshot()
        val selected = snapshot.selected
        val items = snapshot.profiles.map { item ->
            if (item.id == selected) item.copy(
                rules = SagerDatabase.rulesDao.allRules(),
                routeFinal = DataStore.routeFinal,
                dnsMain = DataStore.dnsMain,
                dnsRulesJson = DataStore.activeDnsRulesJson
            ) else item
        }
        check(items.any { it.id == selected }) { "Current profile missing" }
        Backup(selected, items)
    }

    /** Capture only the active inputs while holding the same fence as profile switching.
     * ConfigBuilder uses this detached view after releasing the lock. */
    internal fun <T> editActive(expectedId: String, block: () -> T): T = withDependencyFence {
        check(expectedId == readSnapshot().selected) { "Routing profile changed. Reopen rules." }
        block()
    }

    internal fun activeInputs(): Snapshot = withDependencyFence {
        val stored = readSnapshot()
        stored.profiles.first { it.id == stored.selected }.copy(
            rules = SagerDatabase.rulesDao.allRules(),
            routeFinal = DataStore.routeFinal,
            dnsMain = DataStore.dnsMain,
            dnsRulesJson = DataStore.activeDnsRulesJson
        )
    }

    private fun applyActive(backup: Backup) {
        val target = backup.profiles.first { it.id == backup.selected }
        SagerDatabase.instance.runInTransaction {
            SagerDatabase.rulesDao.reset()
            SagerDatabase.rulesDao.insert(target.rules.map { it.copy() })
        }
        io.nekohasekai.sagernet.database.preference.PublicDatabase.instance.runInTransaction {
            DataStore.routeFinal = target.routeFinal
            DataStore.dnsMain = target.dnsMain
            DataStore.activeDnsRulesJson = target.dnsRulesJson ?: "[]"
        }
    }

    private fun transition(previous: Backup, next: Backup) {
        val validated = decodeBackup(encodeBackup(next))
        io.nekohasekai.sagernet.bg.root.RootBootInputs.change {
            RouteSwitchTransaction.applyJournaled(
                previous, validated,
                { switchJournal.prepare(encodeBackup(it)) },
                ::applyActive,
                { persist(it.profiles, it.selected) },
                switchJournal::clear
            )
        }
    }

    /** Replace all routing profiles only for a validated full Rules backup.
     * Legacy active-only backups retain inactive profiles. */
    @Synchronized
    internal fun restoreBackup(backup: Backup) = withDependencyFence {
        transition(backupSnapshot(), backup)
    }

    private val type = TypeToken.getParameterized(List::class.java, Snapshot::class.java).type
    private val storage by lazy {
        val directory = SagerNet.application.filesDir.canonicalFile
        RouteProfileFence(File(directory, "routing_profiles_v2.lock"))
    }
    private val atomicSnapshot by lazy {
        AtomicFile(File(SagerNet.application.filesDir, "routing_profiles_v2.json"))
    }

    private fun syncSnapshotDirectory() {
        // Android's public OsConstants does not expose O_DIRECTORY.
        // The app-private filesDir is already a known directory; Linux allows
        // opening it read-only and syncing its metadata with fsync.
        val fd = Os.open(SagerNet.application.filesDir.absolutePath, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }

    private val switchJournal by lazy {
        RouteSwitchJournal(File(SagerNet.application.filesDir, "routing_switch_v1.pending"), ::syncSnapshotDirectory)
    }

    private var fenceDepth = 0

    private fun recoverInterruptedSwitch() {
        val record = switchJournal.read() ?: return
        val previous = decodeBackup(record)
        io.nekohasekai.sagernet.bg.root.RootBootInputs.change {
            RouteSwitchTransaction.recover(previous, ::applyActive,
                { persist(it.profiles, it.selected) }, switchJournal::clear)
        }
        io.nekohasekai.sagernet.ktx.Logs.i("Recovered interrupted routing profile switch")
    }

    internal fun recoverOnStartup() = withDependencyFence { Unit }

    /** All writers and subscription deletion checks use this lock before
     * entering Room. Recover once on the outermost entry, before reading or
     * changing routing state. Never hold across network I/O or suspension. */
    @Synchronized
    internal fun <T> withDependencyFence(block: () -> T): T = storage.withLock {
        val outer = fenceDepth++ == 0
        try {
            if (outer) recoverInterruptedSwitch()
            block()
        } finally {
            fenceDepth--
        }
    }

    private fun readSnapshot(): Backup {
        val file = atomicSnapshot.baseFile
        if (file.exists() || File(file.path + ".bak").exists() || File(file.path + ".new").exists()) {
            // Fail closed on unreadable/corrupt storage. Never replace it with
            // a cached legacy copy after migration.
            return decodeBackup(atomicSnapshot.readFully().toString(Charsets.UTF_8))
        }
        // One-time import of the previous preference format. Keep the old
        // preferences untouched; subsequent reads use only the atomic file.
        val legacy = SagerNet.application.getSharedPreferences("routing_profiles_v1", 0)
        val saved = legacy.getString("profiles", null)
        val items = if (saved != null) gson.fromJson<List<Snapshot>>(saved, type)
            else listOf(Snapshot("default", "Default", emptyList(), "proxy", "remote"))
        val selected = legacy.getString("selected", "default") ?: "default"
        val snapshot = Backup(selected, items)
        persist(snapshot.profiles, snapshot.selected)
        return snapshot
    }

    @Synchronized
    fun all(): MutableList<Snapshot> = withDependencyFence {
        readSnapshot().profiles.toMutableList()
    }

    @Synchronized
    fun selectedId(): String = withDependencyFence { readSnapshot().selected }

    // Backup restore holds the same dependency fence for the whole operation.
    // These methods only read/write the stored snapshot, not the active Room table.
    internal fun storedBackupSnapshot(): Backup = withDependencyFence { readSnapshot() }

    internal fun publishStoredBackup(backup: Backup) = withDependencyFence {
        persist(backup.profiles, backup.selected)
    }

    private fun persist(items: List<Snapshot>, selected: String) {
        val json = encodeBackup(Backup(selected, items))
        decodeBackup(json)
        val stream = atomicSnapshot.startWrite()
        try {
            stream.write(json.toByteArray(Charsets.UTF_8))
            // AtomicFile may log rather than throw on a failed sync/rename.
            // Sync explicitly and verify that the new snapshot was published.
            stream.fd.sync()
        } catch (e: Exception) {
            atomicSnapshot.failWrite(stream)
            throw e
        }
        atomicSnapshot.finishWrite(stream)
        syncSnapshotDirectory()
        check(atomicSnapshot.readFully().contentEquals(json.toByteArray(Charsets.UTF_8))) {
            "Unable to publish routing profiles"
        }
    }

    /** Save the active profile before switching; never modify another profile's rules. */
    fun select(id: String) {
        val changed = withDependencyFence {
            val previous = backupSnapshot()
            if (id == previous.selected) return@withDependencyFence false
            require(previous.profiles.any { it.id == id }) { "Profile missing" }
            val profiles = previous.profiles.map { item ->
                if (item.id == id && id == "default") item.copy(rules = item.rules.map { rule ->
                    if (rule.name == "Analysis" &&
                        rule.domains == "domain:appcenter.ms\ndomain:firebase.io\ndomain:crashlytics.com") {
                        rule.copy(domains = "appcenter.ms\nfirebase.io\ncrashlytics.com")
                    } else rule
                }) else item
            }
            transition(previous, Backup(id, profiles))
            true
        }
        // Reload only after publishing the new selection and releasing the fence.
        if (changed) SagerNet.notifyRoutingChanged()
    }

    internal fun copiedProfile(source: Snapshot, id: String, name: String): Snapshot {
        require(id.isNotBlank() && id != source.id && id != "default") { "Invalid new profile ID" }
        require(name.isNotBlank()) { "Profile name cannot be empty" }
        // Preserve effective priority, including legacy equal-order rows.
        val rules = source.rules.sortedWith(compareBy<RuleEntity> { it.userOrder }.thenBy { it.id })
            .map { it.copy(id = 0L, packages = it.packages.toSet()) }
        return Snapshot(id, name.trim(), rules, source.routeFinal, source.dnsMain,
            source.dnsRulesJson ?: "[]")
    }

    internal fun withoutProfile(snapshot: Backup, id: String): Backup {
        require(id != "default") { "Default profile cannot be deleted" }
        require(id != snapshot.selected) { "Select another routing profile before deleting the active profile" }
        require(snapshot.profiles.any { it.id == id }) { "Profile not found" }
        return snapshot.copy(profiles = snapshot.profiles.filterNot { it.id == id })
    }

    @Synchronized
    fun duplicate(sourceId: String, name: String): String = withDependencyFence {
        val snapshot = backupSnapshot()
        val source = snapshot.profiles.firstOrNull { it.id == sourceId } ?: error("Profile not found")
        val id = UUID.randomUUID().toString()
        persist(snapshot.profiles + copiedProfile(source, id, name), snapshot.selected)
        id
    }

    @Synchronized
    fun create(name: String, copyActive: Boolean = false): String = withDependencyFence {
        require(name.isNotBlank()) { "Profile name cannot be empty" }
        val snapshot = readSnapshot()
        val profiles = snapshot.profiles.toMutableList()
        val id = UUID.randomUUID().toString()
        val fresh = if (copyActive) {
            val source = backupSnapshot().profiles.first { it.id == snapshot.selected }
            copiedProfile(source, id, name)
        } else Snapshot(id, name.trim(), emptyList(), DataStore.routeFinal, DataStore.dnsMain, "[]")
        profiles.add(fresh)
        persist(profiles, snapshot.selected)
        id
    }

    @Synchronized
    fun rename(id: String, name: String) = withDependencyFence {
        require(name.isNotBlank())
        val snapshot = readSnapshot()
        val profiles = snapshot.profiles
        val target = profiles.firstOrNull { it.id == id } ?: error("Profile not found")
        target.name = name.trim()
        persist(profiles, snapshot.selected)
    }

    @Synchronized
    fun delete(id: String) = withDependencyFence {
        val updated = withoutProfile(readSnapshot(), id)
        persist(updated.profiles, updated.selected)
    }

    fun saveActiveDnsRules(id: String, expected: String, updated: String) {
        withDependencyFence {
            check(id == selectedId()) { "Routing profile changed. Reopen DNS Rules." }
            check(expected == DataStore.activeDnsRulesJson) { "DNS rules changed. Reopen DNS Rules." }
            io.nekohasekai.sagernet.fmt.ManagedDnsRules.decode(updated)
            DataStore.activeDnsRulesJson = updated
        }
        SagerNet.notifyRoutingChanged()
    }

    fun ruleCount(profile: Snapshot): Int =
        if (profile.id == selectedId()) SagerDatabase.rulesDao.allRules().size else profile.rules.size
}
