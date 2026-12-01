package io.nekohasekai.sagernet.bg.root

import android.os.Process
import android.system.Os
import android.system.OsConstants
import io.nekohasekai.sagernet.SagerNet
import java.io.File

/** All live ROOT and VPN recovery files are in private app storage.
 * Only the service.d entry point remains outside. */
internal object RootRuntimeLayout {
    private val app get() = SagerNet.application
    val base: File get() = File(app.filesDir.canonicalFile, "niefiggerhub")
    val assets: File get() = File(base, "assets")
    val logs: File get() = File(base, "logs")
    val recovery: File get() = File(base, "recovery")
    val subscriptionLocks: File get() = File(base, "subscription-locks")

    private fun privateDirectory(file: File): Boolean = runCatching {
        if (!file.exists() && !file.mkdir() && !file.isDirectory) return false
        val stat = Os.lstat(file.absolutePath)
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid != Process.myUid() ||
            file.canonicalFile != file.absoluteFile) return false
        Os.chmod(file.absolutePath, 448) // 0700
        true
    }.getOrDefault(false)

    fun ensureSubscriptionLocks(): Boolean = runCatching {
        privateDirectory(base) && privateDirectory(subscriptionLocks)
    }.getOrDefault(false)

    fun ensureAssets(): Boolean = runCatching {
        privateDirectory(base) && privateDirectory(assets)
    }.getOrDefault(false)

    fun ensure(): Boolean = runCatching {
        privateDirectory(base) && privateDirectory(logs)
    }.getOrDefault(false)

    /** Shell-side directory preparation for the root-owned children.
     * The app owns the parent; never change its UID or grant wider access. */
    fun rootDirectoryCommand(path: String): String {
        require(File(path).parentFile == base) { "Not a direct private runtime child" }
        val q = RootShell.q(path)
        return "mkdir -p $q && test ! -L $q && test -d $q && test \"\$(stat -c %u $q)\" = 0 && chmod 700 $q || exit 1"
    }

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
