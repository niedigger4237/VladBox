package io.nekohasekai.sagernet.bg.root

import android.os.Process
import android.system.Os
import android.system.OsConstants
import io.nekohasekai.sagernet.SagerNet
import java.io.File
import java.io.RandomAccessFile

/** All live ROOT and VPN recovery files are in private app storage.
 * The service.d entry point and legacy migration source remain outside. */
internal object RootRuntimeLayout {
    const val LEGACY_BASE = "/data/adb/nekobox"
    const val legacyRecovery = "$LEGACY_BASE/tether-recovery"
    private val app get() = SagerNet.application
    val base: File get() = File(app.filesDir.canonicalFile, "niefiggerhub")
    val assets: File get() = File(base, "assets")
    val logs: File get() = File(base, "logs")
    val recovery: File get() = File(base, "recovery")
    private val marker get() = File(app.noBackupFilesDir, "root-private-runtime-v1")
    val migrated: Boolean get() = marker.isFile

    private fun privateDirectory(file: File): Boolean = runCatching {
        if (!file.exists() && !file.mkdir() && !file.isDirectory) return false
        val stat = Os.lstat(file.absolutePath)
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid != Process.myUid() ||
            file.canonicalFile != file.absoluteFile) return false
        Os.chmod(file.absolutePath, 448) // 0700
        true
    }.getOrDefault(false)

    fun ensureAssets(): Boolean = runCatching {
        privateDirectory(base) && privateDirectory(assets)
    }.getOrDefault(false)

    fun ensure(): Boolean = runCatching {
        privateDirectory(base) && privateDirectory(logs)
    }.getOrDefault(false)

    @Synchronized
    fun migrate(action: () -> String?): String? = runCatching {
        if (!ensure()) return "Cannot create private ROOT directory"
        if (migrated) return null
        RandomAccessFile(File(app.noBackupFilesDir, "root-private-runtime.lock"), "rw").use { file ->
            file.channel.lock().use {
                if (migrated) return null
                action()?.let { return it }
                val temp = File.createTempFile("root-private-runtime-", ".tmp", marker.parentFile)
                try {
                    temp.writeText("1")
                    check(temp.renameTo(marker))
                } finally {
                    temp.delete()
                }
            }
        }
        null
    }.getOrElse { "ROOT private runtime migration failed: ${it.javaClass.simpleName}" }

    /** Native log opener uses the parent owner. Precreate the other core
     * and helper logs as the app UID to retain private permissions/labels. */
    fun resetLogs(): Boolean = runCatching {
        if (!ensure()) return false
        for (name in listOf("sing-box.log", "asteriskd.log", "error.log", "tun2socks.log", "asteriskd.out")) {
            val file = File(logs, name)
            if (file.exists() || runCatching { Os.lstat(file.absolutePath) }.isSuccess) {
                val stat = Os.lstat(file.absolutePath)
                if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_uid !in listOf(0, Process.myUid()) ||
                    stat.st_nlink.toLong() != 1L || !file.delete()) return false
            }
            check(file.createNewFile())
            Os.chmod(file.absolutePath, 384) // 0600
        }
        true
    }.getOrDefault(false)
}
