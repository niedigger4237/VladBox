package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted credentials are excluded from Android backup and bound to this installation. */
internal class AndroidWarpAccountStore(context: Context) : WarpAccountStore {
    private val path = File(context.noBackupFilesDir, "warp-wireguard.v1")
    private val file = AtomicFile(path)
    private val alias = "niefiggerhub.warp.account.v1"

    private val pending = File(path.path + ".new")
    private val backup = File(path.path + ".bak")
    override fun exists(): Boolean = path.exists() || backup.exists() || pending.exists()

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "Saved WARP account key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }

    @Synchronized
    override fun load(): WarpAccount? {
        if (!exists()) return null
        try {
            val blob = file.openRead().use { input ->
                check(input.channel.size() in 29L..WarpAccountCodec.MAX_ENCRYPTED_SIZE.toLong())
                WarpAccountBlob.read(input, 29)
            }
            check(blob[0].toInt() == 1)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, blob.copyOfRange(1, 13)))
            val clear = cipher.doFinal(blob, 13, blob.size - 13)
            try { return WarpAccountCodec.decode(clear) } finally { clear.fill(0) }
        } catch (_: Exception) {
            throw IllegalStateException("Cannot read saved WARP account. Clear it before registering again.")
        }
    }

    @Synchronized
    override fun save(account: WarpAccount) {
        val clear = WarpAccountCodec.encode(account)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(true))
            check(cipher.iv.size == 12)
            val blob = byteArrayOf(1) + cipher.iv + cipher.doFinal(clear)
            check(blob.size <= WarpAccountCodec.MAX_ENCRYPTED_SIZE)
            val output = file.startWrite()
            try {
                output.write(blob)
                file.finishWrite(output)
            } catch (failure: Throwable) {
                file.failWrite(output)
                throw failure
            }
        } catch (_: Exception) {
            throw IllegalStateException("Cannot save encrypted WARP account")
        } finally { clear.fill(0) }
    }

    @Synchronized
    override fun clear() {
        file.delete()
        // Some platform AtomicFile versions do not know about .new.
        if (pending.exists()) check(pending.delete()) { "Cannot clear pending account file" }
        if (backup.exists()) check(backup.delete()) { "Cannot clear account backup" }
        check(!exists()) { "Cannot clear saved WARP account" }
    }
}
