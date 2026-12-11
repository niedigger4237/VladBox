package com.niefigger.hub.subscription.http

import android.annotation.SuppressLint
import android.provider.Settings
import android.util.AtomicFile
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.database.RouteProfileFence
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.subscription.resolve.SubscriptionResolver
import com.niefigger.hub.util.android.app
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Installation-local assignments, excluded from app and Android backups. */
internal object SubscriptionDeviceIds {
    // Android may expose the same private storage through /data/user/0
    // and /data/data. Resolve the trusted parent before constructing the fence.
    private val storage by lazy { SubscriptionIdentityPaths(app.noBackupFilesDir) }
    private val directory get() = storage.directory
    private val fence by lazy { RouteProfileFence(storage.lockFile) }

    private fun read(file: File): String? {
        if (!file.exists() && !File(file.path + ".bak").exists()) return null
        return AtomicFile(file).openRead().use {
            require(it.available() == 36) { "Invalid subscription identity record" }
            it.readBytes().toString(Charsets.US_ASCII).also { value ->
                require(SubscriptionDeviceIdentity.isUuid(value))
            }
        }
    }

    private fun write(file: File, value: String) {
        require(SubscriptionDeviceIdentity.isUuid(value))
        val target = AtomicFile(file)
        val stream = target.startWrite()
        try {
            stream.write(value.toByteArray(Charsets.US_ASCII))
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
        check(read(file) == value) { "Unable to persist subscription identity" }
    }

    private fun seed(): String {
        val file = File(directory, "installation")
        return read(file) ?: UUID.randomUUID().toString().also { write(file, it) }
    }

    private fun scopeFile(scope: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return File(directory, "origin-$name")
    }

    // Read only on a first request for a previously enabled v2 identity.
    @SuppressLint("HardwareIds")
    private fun oldAndroidId(): String? =
        Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID)

    fun get(scope: String, current: SubscriptionBean): String = fence.withLock {
        check(directory.isDirectory || directory.mkdirs()) { "Identity directory unavailable" }
        val target = scopeFile(scope)
        val existing = read(target)
        if (existing != null) return@withLock existing

        // Preserve a pre-existing assignment for the provider even when a new
        // group for that origin refreshes first. Ignore unresolvable wrappers.
        val legacyCandidate = current.legacyDeviceId == true ||
            HubDatabase.groupDao.allGroups().any { group ->
                val sub = group.subscription
                sub?.legacyDeviceId == true && runCatching {
                    SubscriptionRequestOptions.origin(SubscriptionResolver.resolve(sub.link)) == scope
                }.getOrDefault(false)
            }
        val value = SubscriptionDeviceIdentity.choose(null, legacyCandidate, scope, ::oldAndroidId, ::seed)
        write(target, value)
        value
    }
}
