package com.niefigger.hub.bg.root

import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.util.logging.Logs
import org.json.JSONObject
import java.io.File

/** ROOT always uses the core packaged with this application.
 * Existing downloaded versions and consent files are intentionally ignored.
 * Preserve the executable path and fingerprint cache for boot/DNS ownership.
 */
object RootCore {
    val BASE get() = RootRuntimeLayout.base.absolutePath
    val bundled: File
        get() = File(NieFiggerHub.application.applicationInfo.nativeLibraryDir, "libsingbox.so")

    data class Active(val path: String, val label: String, val bundled: Boolean, val patched: Boolean = bundled)

    fun selectedLabel(): String = if (resolve() != null) "Bundled (NF Core)" else "Unavailable"

    fun resolve(): Active? = bundled.takeIf { it.isFile && it.length() > 0L }
        ?.let { Active(it.absolutePath, "bundled", true) }

    private data class BundledIdentity(
        val path: String,
        val size: Long,
        val modified: Long,
        val device: Long,
        val inode: Long,
        val changed: Long,
        val apkUpdated: Long
    ) {
        fun toJson() = JSONObject().apply {
            put("path", path)
            put("size", size)
            put("modified", modified)
            put("device", device)
            put("inode", inode)
            put("changed", changed)
            put("apkUpdated", apkUpdated)
        }

        fun matches(json: JSONObject): Boolean =
            json.optString("path") == path &&
                json.optLong("size", -1) == size &&
                json.optLong("modified", -1) == modified &&
                json.optLong("device", -1) == device &&
                json.optLong("inode", -1) == inode &&
                json.optLong("changed", -1) == changed &&
                json.optLong("apkUpdated", -1) == apkUpdated
    }

    private data class BundledFingerprint(val identity: BundledIdentity, val hash: String)
    private var bundledFingerprint: BundledFingerprint? = null
    private val validFingerprint = Regex("[0-9a-fA-F]{64}")
    private val fingerprintCacheFile: File
        get() = File(NieFiggerHub.application.noBackupFilesDir, "root-core-fingerprint-v1.json")

    private fun bundledIdentity(file: File): BundledIdentity? {
        if (file.absolutePath != bundled.absolutePath) return null
        return runCatching {
            val stat = android.system.Os.stat(file.absolutePath)
            if (!android.system.OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0) return null
            val app = NieFiggerHub.application
            val updated = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
            BundledIdentity(file.absolutePath, stat.st_size, file.lastModified(),
                stat.st_dev, stat.st_ino, stat.st_ctime, updated)
        }.getOrNull()
    }

    private fun readFingerprint(identity: BundledIdentity): String? = runCatching {
        val cache = fingerprintCacheFile
        if (!cache.isFile || cache.length() !in 1L..4096L) return null
        val json = JSONObject(cache.readText(Charsets.UTF_8))
        if (json.optInt("version") != 1 || !identity.matches(json.getJSONObject("identity"))) return null
        json.optString("sha256").takeIf { validFingerprint.matches(it) }
    }.getOrNull()

    private fun saveFingerprint(value: BundledFingerprint) {
        // Unique temporary file + atomic rename: readers never see partial JSON,
        // even if another app process starts at the same time.
        runCatching {
            val target = fingerprintCacheFile
            val temp = File.createTempFile("root-fingerprint-", ".tmp", target.parentFile)
            try {
                temp.writeText(JSONObject().apply {
                    put("version", 1)
                    put("identity", value.identity.toJson())
                    put("sha256", value.hash)
                }.toString(), Charsets.UTF_8)
                check(temp.renameTo(target))
            } finally {
                temp.delete()
            }
        }.onFailure { Logs.w("ROOT fingerprint cache write failed: ${it.javaClass.simpleName}") }
    }

    // Diagnostic cache only. External cores are always hashed; the cache does
    // not replace signature verification or the normal sing-box config check.
    @Synchronized
    fun fingerprint(binary: String): String {
        val file = File(binary)
        val identity = bundledIdentity(file)
        if (identity != null) {
            bundledFingerprint?.takeIf { it.identity == identity }?.let {
                Logs.i("ROOT fingerprint: memory cache hit")
                return it.hash
            }
            readFingerprint(identity)?.let { hash ->
                bundledFingerprint = BundledFingerprint(identity, hash)
                Logs.i("ROOT fingerprint: disk cache hit")
                return hash
            }
        }
        Logs.i("ROOT fingerprint: calculating SHA256")
        val result = RootShell.run("sha256sum ${RootShell.q(binary)}")
        val hash = result.out.trim().substringBefore(" ")
            .takeIf { result.ok && validFingerprint.matches(it) } ?: "unavailable"
        // Never cache a failed calculation or a file that changed while hashing.
        if (identity != null && hash != "unavailable" && bundledIdentity(file) == identity) {
            val value = BundledFingerprint(identity, hash)
            bundledFingerprint = value
            saveFingerprint(value)
        }
        return hash
    }

    fun versionOf(binary: String): String? {
        val r = RootShell.run("${RootShell.q(binary)} version")
        return if (r.ok) r.out.lines().firstOrNull()?.trim() else null
    }

    fun check(binary: String, config: File): String? {
        val r = RootShell.run("${RootShell.q(binary)} check -c ${RootShell.q(config)}")
        return if (r.ok) null else (r.err.ifBlank { r.out }).ifBlank { "check failed" }
    }
}
