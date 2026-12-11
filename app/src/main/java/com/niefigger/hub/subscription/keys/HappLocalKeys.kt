package com.niefigger.hub.subscription.keys

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import com.niefigger.hub.database.RouteProfileFence
import com.niefigger.hub.subscription.parse.HappKeyProvider
import com.niefigger.hub.subscription.parse.HappSubscriptionLink
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.encoding.Base64Codec
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.PrivateKey
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/** Local-only, never exported by backups. No cleartext key files are written. */
internal object HappLocalKeys {
    private const val ALIAS = "niefigger.happ.authorized.v1"
    private val directory get() = File(app.noBackupFilesDir, "authorized-happ-v1")
    // Stable lock outside the key directory: clearing keys must never remove it.
    private val fence by lazy { RouteProfileFence(File(app.noBackupFilesDir, "authorized-happ-v1.lock")) }
    private val flag get() = File(directory, "enabled")
    private fun file(slot: String) = File(directory, HappAuthorizedKey.slot(slot).replace(':', '_') + ".key")
    private val filePattern = Regex("crypt(?:[234])?\\.key|crypt5_[A-Za-z0-9_-]{8}\\.key")
    private fun keyFiles() = directory.listFiles().orEmpty().mapNotNull {
        val name = it.name.removeSuffix(".bak")
        if (filePattern.matches(name)) File(directory, name) else null
    }.distinctBy { it.name }
    private fun residueFiles() = directory.listFiles().orEmpty().filter {
        filePattern.matches(it.name.removeSuffix(".bak").removeSuffix(".new"))
    }
    private fun supported() = Build.VERSION.SDK_INT >= 23

    fun identifiers(): List<String> = if (supported()) fence.withLock {
        keyFiles().map {
            it.name.removeSuffix(".key").let { id ->
                if (id.startsWith("crypt5_")) "crypt5:" + id.substring(7) else id
            }
        }.sorted()
    } else emptyList()
    fun count(): Int = identifiers().size
    fun enabled(): Boolean = supported() && fence.withLock { flag.isFile }

    fun setEnabled(value: Boolean) = fence.withLock {
        require(supported())
        if (value) {
            require(count() > 0)
            check(directory.isDirectory || directory.mkdirs())
            check(flag.isFile || flag.createNewFile())
        } else check(!flag.exists() || flag.delete())
    }

    fun install(slot: String, origin: String, input: InputStream) = fence.withLock {
        require(supported())
        val id = HappAuthorizedKey.slot(slot)
        val scope = HappAuthorizedKey.origin(origin)
        val der = HappAuthorizedKey.read(input)
        try {
            check(directory.isDirectory || directory.mkdirs())
            val record = JSONObject().put("origin", scope).put("pkcs8", Base64Codec.encode(der))
                .toString().toByteArray(Charsets.UTF_8)
            try {
                val data = encrypt(id, record)
                val target = AtomicFile(file(id))
                val stream = target.startWrite()
                try {
                    stream.write(data)
                    target.finishWrite(stream)
                } catch (e: Exception) {
                    target.failWrite(stream)
                    throw e
                }
            } finally { record.fill(0) }
        } finally { der.fill(0) }
    }

    fun remove(slot: String) = fence.withLock {
        require(supported())
        val target = AtomicFile(file(slot))
        target.delete()
        check(!target.baseFile.exists() && !File(target.baseFile.path + ".bak").exists() &&
            !File(target.baseFile.path + ".new").exists())
        if (count() == 0) setEnabled(false)
    }

    fun clear() = fence.withLock {
        require(supported())
        setEnabled(false)
        keyStore().deleteEntry(ALIAS)
        keyFiles().forEach { AtomicFile(it).delete() }
        residueFiles().forEach { check(!it.exists() || it.delete()) }
        check(residueFiles().isEmpty())
    }

    fun resolve(link: String): HappSubscriptionLink.Result = fence.withLock {
        if (!enabled()) return@withLock HappSubscriptionLink.parse(link)
        var allowed: String? = null
        fun lookup(id: String): PrivateKey? = try {
            val record = readRecord(id)
            allowed = record?.first
            record?.second
        } catch (_: Exception) { null }
        val keys = object : HappKeyProvider {
            override fun legacyKey(generation: Int): PrivateKey? =
                lookup(if (generation == 1) "crypt" else "crypt" + generation)
            override fun crypt5Key(marker: String): PrivateKey? = lookup("crypt5:" + marker)
        }
        val result = HappSubscriptionLink.parse(link, keys)
        if (result is HappSubscriptionLink.Result.Url &&
            allowed?.let { HappAuthorizedKey.matchesOrigin(result.value, it) } != true)
            HappSubscriptionLink.Result.Invalid else result
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @RequiresApi(23)
    private fun secret(create: Boolean): SecretKey {
        val store = keyStore()
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    @RequiresApi(23)
    private fun encrypt(slot: String, bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret(true))
        cipher.updateAAD(slot.toByteArray(Charsets.UTF_8))
        require(cipher.iv.size == 12)
        return cipher.iv + cipher.doFinal(bytes)
    }

    @RequiresApi(23)
    private fun readRecord(slot: String): Pair<String, PrivateKey>? {
        val target = AtomicFile(file(slot))
        if (!target.baseFile.exists() && !File(target.baseFile.path + ".bak").exists()) return null
        val wire = target.openRead().use {
            require(it.available() in 29..32768)
            it.readBytes()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(false), GCMParameterSpec(128, wire.copyOfRange(0, 12)))
        cipher.updateAAD(slot.toByteArray(Charsets.UTF_8))
        val record = cipher.doFinal(wire, 12, wire.size - 12)
        try {
            val json = JSONObject(record.toString(Charsets.UTF_8))
            val origin = HappAuthorizedKey.origin(json.getString("origin"))
            val der = Base64Codec.decode(json.getString("pkcs8"))
            try { return origin to HappAuthorizedKey.parse(der) } finally { der.fill(0) }
        } finally { record.fill(0) }
    }
}
