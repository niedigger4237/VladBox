package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.fmt.SrsMetadata
import io.nekohasekai.sagernet.fmt.SrsSourcePolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import java.security.MessageDigest

/** Optional local assets section. Only managed SRS files and their two
 * metadata sidecars may be replaced. Never follow paths from a backup. */
internal object BackupAssets {
    private const val MAX_BYTES = 24 * 1024 * 1024
    private const val MAX_FILES = 4096
    private const val MAX_METADATA = 16384
    data class Entry(val name: String, val bytes: ByteArray, val source: String?, val version: String?)
    data class Snapshot(val entries: List<Entry>, val deleted: Set<String>, val provider: Int,
                        val geoipSource: String, val geositeSource: String)

    private val prefs get() = SagerNet.application.getSharedPreferences("deleted_srs", 0)
    private val directory get() = SagerNet.application.externalAssets
    private val fence by lazy { RouteProfileFence(File(directory, ".srs-mutation.lock")) }

    private fun syncDirectory(dir: File) {
        // Android's public OsConstants has no O_DIRECTORY. Open the known
        // app-private directory read-only, as in RouteProfiles, and verify
        // the descriptor type before syncing its metadata.
        check(dir.isDirectory && dir.canonicalFile == dir.absoluteFile) { "Invalid SRS directory" }
        val fd = android.system.Os.open(dir.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        try {
            check(android.system.OsConstants.S_ISDIR(android.system.Os.fstat(fd).st_mode)) { "Invalid SRS directory descriptor" }
            android.system.Os.fsync(fd)
        } finally { android.system.Os.close(fd) }
    }

    private fun transaction() = SrsFileTransaction(directory, ::syncDirectory,
        { name -> prefs.getBoolean(name, false) },
        { flags ->
            val editor = prefs.edit()
            flags.forEach { (name, deleted) ->
                if (deleted) editor.putBoolean(name, true) else editor.remove(name)
            }
            check(editor.commit()) { "Cannot restore SRS deletion state" }
        })

    fun <T> withLock(block: () -> T): T = fence.withLock {
        transaction().recover()
        block()
    }

    private fun revisions() = SrsRevisionFence(directory, ::syncDirectory)

    /** Scope capture must share the publication lock with asset mutations. */
    // Background config readers must not restore main-process preferences.
    fun <T> withStableAssets(block: () -> T): T = fence.withLock {
        check(!File(directory, ".srs-txn-active").exists()) {
            "Unfinished SRS transaction; reopen the app to recover Assets"
        }
        block()
    }

    fun <T> withCacheEpoch(block: (String) -> T): T = withStableAssets {
        block(revisions().cacheEpoch())
    }

    data class Admission(val ticket: SrsRevisionFence.Ticket, val exists: Boolean, val source: String?)

    fun admission(name: String): Admission = withLock {
        require(validName(name))
        requireNoStemCollision(name)
        val source = sidecar(name, ".source-url.txt")
        val value = if (source.isFile) {
            require(source.length() <= MAX_METADATA) { "SRS source metadata is too large" }
            source.readText().trim().takeIf { it.isNotEmpty() }
        } else null
        Admission(revisions().ticket(name), safeFile(name).isFile, value)
    }

    fun requireCurrent(expected: SrsRevisionFence.Ticket) = withLock {
        check(revisions().isCurrent(expected)) { "SRS changed during operation: ${expected.name}; retry" }
    }

    private fun requireNoStemCollision(name: String) {
        val stem = name.substringBeforeLast('.')
        check(requireNotNull(directory.listFiles()).none {
            it.name != name && validName(it.name) && it.name.substringBeforeLast('.') == stem
        }) {
            "Conflicting SRS metadata filenames: $name"
        }
    }

    private fun cleanupRevisionMarkers(block: () -> Unit) {
        // Asset deletion/restore has already committed. A cleanup failure
        // must not report that the committed operation failed; retry at startup.
        runCatching(block).onFailure { io.nekohasekai.sagernet.ktx.Logs.w(it) }
    }

    fun recoverOnStartup() = withLock {
        cleanupRevisionMarkers { revisions().pruneOrphans() }
        // Main-process startup precedes its UI transfers. Restrict cleanup to
        // recognized staging names and older files; never touch journals or live SRS.
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        val temporary = Regex("(srs-[0-9]+\\.download|(?:import-|bundled-srs-|\\.backup-srs-|\\.srs-revision-)[0-9]+\\.tmp)")
        directory.listFiles().orEmpty().forEach { file ->
            if (temporary.matches(file.name) && file.isFile &&
                file.canonicalFile == file.absoluteFile && file.lastModified() in 1L until cutoff) {
                file.delete()
            }
        }
    }

    private fun namesFor(name: String): List<String> {
        require(validName(name))
        val stem = name.substringBeforeLast('.')
        return listOf(name, "$stem.source-url.txt", "$stem.version.txt")
    }

    private fun readMetadata(file: File): String? =
        if (file.isFile && file.length() <= MAX_METADATA) file.readText().trim().takeIf { it.isNotEmpty() } else null

    data class DisplayAsset(val file: File, val description: String, val bytes: Long, val modified: Long, val canUpdate: Boolean)

    fun displayAssets(): List<DisplayAsset> = withStableAssets {
        requireNotNull(directory.listFiles()) { "Cannot list SRS files" }
            .filter { it.isFile && it.name.endsWith(".srs", true) && !it.name.startsWith(".srs-rev-") }
            .sortedBy { it.name }.map { file ->
            if (!validName(file.name) || file.canonicalFile != file.absoluteFile) {
                return@map DisplayAsset(file, "Unsupported SRS filename or path", 0L, 0L, false)
            }
            val description = runCatching { displayDescription(file.name) }.getOrDefault("SRS metadata unavailable")
            val source = runCatching { readMetadata(sidecar(file.name, ".source-url.txt"))?.let(SrsSourcePolicy::exact) }.getOrNull()
            DisplayAsset(file, description, file.length(), file.lastModified(), source != null && !SrsSourcePolicy.protectedLocal(file.name))
        }
    }

    /** Called on IO while listing stable assets. Older files need no download
     * to expose their actual SRS format and fingerprint. */
    fun displayDescription(name: String): String = withStableAssets {
        require(validName(name))
        val previous = readMetadata(sidecar(name, ".version.txt"))
        val source = readMetadata(sidecar(name, ".source-url.txt"))
        val fallback = source?.let {
            runCatching { io.nekohasekai.sagernet.fmt.SrsSourcePolicy.label(
                io.nekohasekai.sagernet.fmt.SrsSourcePolicy.exact(it)) }.getOrNull()
        } ?: "Local / unknown source"
        val identity = SrsMetadata.identity(safeFile(name))
        SrsMetadata.complete(previous, fallback, identity)
    }

    data class SourceTarget(val admission: Admission, val identity: SrsMetadata.Identity, val localOnly: Boolean)

    fun sourceTarget(name: String): SourceTarget = withLock {
        val captured = admission(name)
        check(captured.exists && !prefs.getBoolean(name, false)) { "SRS is no longer installed: $name" }
        val version = readMetadata(sidecar(name, ".version.txt"))
        SourceTarget(captured, SrsMetadata.identity(safeFile(name)),
            version?.substringBefore(" | SRS v") == SrsSourcePolicy.LOCAL_LABEL)
    }

    /** Assign an update destination, not a claim about historical provenance.
     * No live SRS bytes, mtime, deletion markers or DNS cache epoch change. */
    fun assignSource(target: SourceTarget, requested: String?, automatic: Boolean = false): Boolean = withLock {
        val name = target.admission.ticket.name
        val now = admission(name)
        check(now == target.admission && now.exists && !prefs.getBoolean(name, false)) {
            "SRS changed during source selection: $name; retry"
        }
        val identity = SrsMetadata.identity(safeFile(name))
        check(identity == target.identity) { "SRS content changed: $name; retry" }
        val source = requested?.let(SrsSourcePolicy::exact)
        require(source == null || !SrsSourcePolicy.protectedLocal(name)) { "Built-in local SRS cannot have a remote source" }
        if (automatic) {
            check(now.source == null && !target.localOnly && source in SrsSourcePolicy.candidates(name))
        }
        val label = if (source == null) SrsSourcePolicy.LOCAL_LABEL
            else (if (automatic) "Matched source: " else "Assigned source: ") + SrsSourcePolicy.label(source)
        val description = SrsMetadata.describe(label, identity)
        val sourceFile = sidecar(name, ".source-url.txt")
        val versionFile = sidecar(name, ".version.txt")
        if (now.source == source && (source != null || !sourceFile.exists()) &&
            readMetadata(versionFile) == description) return@withLock false
        revisions().sourceChanged(name)
        transaction().run(listOf(sourceFile.name, versionFile.name), emptyList()) {
            write(sourceFile, source?.toByteArray(Charsets.UTF_8))
            write(versionFile, description.toByteArray(Charsets.UTF_8))
        }
        true
    }

    /** Caller has already validated the staged bytes. */
    fun install(staged: File, name: String, source: String?, version: String?,
                expected: SrsRevisionFence.Ticket? = null): Boolean = withLock {
        require(validName(name))
        check(staged.parentFile == directory && staged.canonicalFile == staged.absoluteFile &&
            staged.isFile && staged.name != name) { "Invalid staged SRS file" }
        require((source?.length ?: 0) <= MAX_METADATA && (version?.length ?: 0) <= MAX_METADATA)
        requireNoStemCollision(name)
        if (expected != null) check(expected.name == name && revisions().isCurrent(expected)) {
            "SRS changed during operation: $name; retry"
        }
        val target = safeFile(name)
        val identity = SrsMetadata.identity(staged)
        val sourceFile = sidecar(name, ".source-url.txt")
        val oldSource = if (sourceFile.isFile && sourceFile.length() <= MAX_METADATA)
            sourceFile.readText().trim().takeIf { it.isNotEmpty() } else null
        // Never trust a version sidecar as proof of current contents.
        if (!prefs.getBoolean(name, false) && oldSource == source &&
            (if (source == null) !sourceFile.exists() else sourceFile.length() <= MAX_METADATA) &&
            runCatching { SrsMetadata.sameContent(target, staged) }.getOrDefault(false)) {
            // A legacy install may contain the same bytes but lack the new
            // format/hash metadata. Publish only its sidecar; preserve mtime,
            // provenance, revision ticket and DNS cache generation.
            val versionFile = sidecar(name, ".version.txt")
            val previous = readMetadata(versionFile)
            val description = SrsMetadata.complete(previous, version ?: "Local", identity)
            if (description != previous) {
                transaction().run(listOf(versionFile.name), emptyList()) {
                    write(versionFile, description.toByteArray(Charsets.UTF_8))
                }
            }
            return@withLock false
        }
        val description = SrsMetadata.describe(version ?: "Local", identity)
        // Sync the new payload before publishing it. The old one is journaled.
        java.io.RandomAccessFile(staged, "rw").use { it.fd.sync() }
        revisions().changed(name)
        transaction().run(namesFor(name), listOf(name)) {
            check(staged.renameTo(safeFile(name))) { "Cannot install $name" }
            write(sidecar(name, ".source-url.txt"), source?.toByteArray(Charsets.UTF_8))
            write(sidecar(name, ".version.txt"), description.toByteArray(Charsets.UTF_8))
            check(prefs.edit().remove(name).commit()) { "Cannot save SRS deletion state" }
        }
        true
    }

    fun delete(name: String) = withLock {
        require(validName(name))
        requireNoStemCollision(name)
        revisions().changed(name)
        transaction().run(namesFor(name), listOf(name)) {
            namesFor(name).forEach { write(safeFile(it), null) }
            check(prefs.edit().putBoolean(name, true).commit()) { "Cannot save SRS deletion state" }
        }
        cleanupRevisionMarkers { revisions().removeDeleted(name) }
    }

    internal fun validName(name: String): Boolean = name.length <= 200 &&
        name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._!-]*\\.[sS][rR][sS]"))
    internal fun validSrs(bytes: ByteArray): Boolean =
        bytes.inputStream().use { io.nekohasekai.sagernet.fmt.SrsIntegrity.valid(it) }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun validate(snapshot: Snapshot) {
        require(snapshot.entries.size <= MAX_FILES && snapshot.deleted.size <= MAX_FILES)
        require(snapshot.entries.map { it.name }.distinct().size == snapshot.entries.size)
        require(snapshot.entries.map { it.name.substringBeforeLast('.') }.distinct().size == snapshot.entries.size) {
            "Conflicting SRS metadata filenames"
        }
        require(snapshot.entries.sumOf { it.bytes.size.toLong() } <= MAX_BYTES) { "SRS backup exceeds 24 MiB" }
        require(snapshot.deleted.all(::validName))
        require(snapshot.entries.none { it.name in snapshot.deleted })
        require(snapshot.provider >= 0 && snapshot.geoipSource.length <= MAX_METADATA &&
            snapshot.geositeSource.length <= MAX_METADATA)
        for (entry in snapshot.entries) {
            require(validName(entry.name) && validSrs(entry.bytes)) { "Invalid SRS backup entry" }
            require((entry.source?.length ?: 0) <= MAX_METADATA && (entry.version?.length ?: 0) <= MAX_METADATA)
        }
    }

    fun encode(snapshot: Snapshot): JSONObject {
        validate(snapshot)
        return JSONObject().apply {
            put("provider", snapshot.provider)
            put("geoipSource", snapshot.geoipSource)
            put("geositeSource", snapshot.geositeSource)
            put("deleted", JSONArray(snapshot.deleted.sorted()))
            put("files", JSONArray().apply {
                for (entry in snapshot.entries) put(JSONObject().apply {
                    put("name", entry.name)
                    put("data", Base64.getEncoder().encodeToString(entry.bytes))
                    put("sha256", digest(entry.bytes))
                    entry.source?.let { put("source", it) }
                    entry.version?.let { put("version", it) }
                })
            })
        }
    }

    fun writeJson(writer: android.util.JsonWriter, snapshot: Snapshot) {
        validate(snapshot)
        writer.beginObject()
        writer.name("provider").value(snapshot.provider.toLong())
        writer.name("geoipSource").value(snapshot.geoipSource)
        writer.name("geositeSource").value(snapshot.geositeSource)
        writer.name("deleted").beginArray()
        snapshot.deleted.sorted().forEach { writer.value(it) }
        writer.endArray()
        writer.name("files").beginArray()
        for (entry in snapshot.entries) {
            writer.beginObject()
            writer.name("name").value(entry.name)
            writer.name("data").value(Base64.getEncoder().encodeToString(entry.bytes))
            writer.name("sha256").value(digest(entry.bytes))
            entry.source?.let { writer.name("source").value(it) }
            entry.version?.let { writer.name("version").value(it) }
            writer.endObject()
        }
        writer.endArray()
        writer.endObject()
    }

    fun decode(json: JSONObject): Snapshot {
        val files = json.getJSONArray("files")
        val deleted = json.getJSONArray("deleted")
        require(files.length() <= MAX_FILES && deleted.length() <= MAX_FILES)
        var remaining = MAX_BYTES
        val entries = List(files.length()) { index ->
            val row = files.getJSONObject(index)
            val name = row.getString("name")
            require(validName(name))
            val encoded = row.getString("data")
            require(encoded.length.toLong() <= ((remaining.toLong() + 2) / 3) * 4)
            val bytes = Base64.getDecoder().decode(encoded)
            require(bytes.size <= remaining && validSrs(bytes) && digest(bytes) == row.getString("sha256")) {
                "Damaged SRS backup entry"
            }
            remaining -= bytes.size
            Entry(name, bytes, if (row.has("source")) row.getString("source") else null,
                if (row.has("version")) row.getString("version") else null)
        }
        val names = List(deleted.length()) { deleted.getString(it) }
        require(names.distinct().size == names.size)
        return Snapshot(entries, names.toSet(), json.getInt("provider"), json.getString("geoipSource"),
            json.getString("geositeSource")).also(::validate)
    }

    private fun safeFile(name: String): File = File(directory, name).also {
        check(it.canonicalFile == it.absoluteFile) { "Unsafe SRS path" }
        check(!it.exists() || it.isFile) { "Invalid SRS file type" }
    }

    private fun sidecar(name: String, suffix: String) = safeFile(name.substringBeforeLast('.') + suffix)
    private fun installed(): List<File> = requireNotNull(directory.listFiles()) { "Cannot list SRS files" }
        .filter { it.name.endsWith(".srs", true) && !it.name.startsWith(".srs-rev-") }.map {
            require(validName(it.name)) { "Unsupported SRS filename" }
            safeFile(it.name)
        }.sortedBy { it.name }

    fun capture(): Snapshot = withLock {
        var remaining = MAX_BYTES.toLong()
        val files = installed()
        require(files.size <= MAX_FILES)
        fun metadata(file: File): String? = if (file.exists()) {
            require(file.length() <= MAX_METADATA)
            file.readText()
        } else null
        val entries = files.map { file ->
            require(file.length() <= remaining) { "SRS backup exceeds 24 MiB" }
            val bytes = file.readBytes()
            remaining -= bytes.size
            require(remaining >= 0)
            Entry(file.name, bytes, metadata(sidecar(file.name, ".source-url.txt")),
                metadata(sidecar(file.name, ".version.txt")))
        }
        val live = entries.mapTo(hashSetOf()) { it.name }
        val deleted = prefs.all.filter { (name, value) -> value == true && name !in live }.keys
        Snapshot(entries, deleted, DataStore.rulesProvider, DataStore.geoipSrsSource,
            DataStore.geositeSrsSource).also(::validate)
    }

    private fun write(file: File, bytes: ByteArray?) {
        if (bytes == null) {
            check(file.delete() || !file.exists()) { "Cannot remove SRS metadata" }
            return
        }
        val temp = File.createTempFile(".backup-srs-", ".tmp", directory)
        try {
            FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
            check(temp.renameTo(file)) { "Cannot publish SRS file" }
        } finally { temp.delete() }
    }

    fun replace(snapshot: Snapshot) = withLock {
        validate(snapshot)
        val before = installed().map { it.name }
        val keep = snapshot.entries.mapTo(hashSetOf()) { it.name }
        val touched = (before + keep).toSet()
        val oldDeleted = prefs.all.filterValues { it == true }.keys.filter(::validName)
        revisions().replacedAll()
        transaction().run(touched.flatMap(::namesFor), touched + oldDeleted + snapshot.deleted) {
            for (name in before.filterNot { it in keep }) {
                write(safeFile(name), null)
                write(sidecar(name, ".source-url.txt"), null)
                write(sidecar(name, ".version.txt"), null)
            }
            for (entry in snapshot.entries) {
                write(safeFile(entry.name), entry.bytes)
                write(sidecar(entry.name, ".source-url.txt"), entry.source?.toByteArray(Charsets.UTF_8))
                val description = SrsMetadata.describe(entry.version ?: "Restored",
                    entry.bytes.inputStream().use(SrsMetadata::identity))
                write(sidecar(entry.name, ".version.txt"), description.toByteArray(Charsets.UTF_8))
            }
            // Preserve explicit deletion markers and avoid clearing unrelated keys.
            val editor = prefs.edit()
            oldDeleted.forEach { editor.remove(it) }
            snapshot.deleted.forEach { editor.putBoolean(it, true) }
            check(editor.commit()) { "Cannot save SRS deletion state" }
        }
        cleanupRevisionMarkers { revisions().pruneOrphans() }
    }
}
