package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.SagerNet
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

    @Synchronized
    fun <T> withLock(block: () -> T): T = block()
    private val prefs get() = SagerNet.application.getSharedPreferences("deleted_srs", 0)
    private val directory get() = SagerNet.application.externalAssets

    internal fun validName(name: String): Boolean = name.length <= 200 &&
        name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._!-]*\\.[sS][rR][sS]"))
    internal fun validSrs(bytes: ByteArray): Boolean = bytes.size >= 5 &&
        bytes[0] == 0x53.toByte() && bytes[1] == 0x52.toByte() &&
        bytes[2] == 0x53.toByte() && bytes[3] != 0.toByte()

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
        .filter { it.name.endsWith(".srs", true) }.map {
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
        for (entry in snapshot.entries) {
            write(safeFile(entry.name), entry.bytes)
            write(sidecar(entry.name, ".source-url.txt"), entry.source?.toByteArray(Charsets.UTF_8))
            write(sidecar(entry.name, ".version.txt"), entry.version?.toByteArray(Charsets.UTF_8))
        }
        for (name in before.filterNot { it in keep }) {
            write(safeFile(name), null)
            write(sidecar(name, ".source-url.txt"), null)
            write(sidecar(name, ".version.txt"), null)
        }
        // Preserve an explicit deletion, even for a bundled standard file.
        val editor = prefs.edit().clear()
        snapshot.deleted.forEach { editor.putBoolean(it, true) }
        check(editor.commit()) { "Cannot save SRS deletion state" }
    }
}
