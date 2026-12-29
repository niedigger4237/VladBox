package com.niefigger.hub.generator.warp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/** Local, length-delimited fingerprints. Even fingerprints only go to protected storage. */
private fun fingerprint(parts: List<String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        val bytes = part.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
        digest.update(0.toByte())
        digest.update(bytes)
    }
    val hex = "0123456789abcdef"
    return buildString(64) {
        for (b in digest.digest()) {
            append(hex[(b.toInt() and 255) ushr 4])
            append(hex[b.toInt() and 15])
        }
    }
}

/** The live handle fences a running search. Only the durable fingerprint survives a restart. */
@ConsistentCopyVisibility
internal data class MasqueNetwork private constructor(private val live: String, val durable: String?) {
    override fun toString() = "MasqueNetwork(redacted)"

    companion object {
        fun capture(handle: String, kind: String, identity: String?, ipv4: Boolean, ipv6: Boolean,
                    routes: List<String>): MasqueNetwork? {
            if (handle.isBlank() || kind.isBlank() || !ipv4 && !ipv6 || routes.isEmpty()) return null
            val topology = listOf(kind, ipv4.toString(), ipv6.toString()) + routes.distinct().sorted()
            val durable = identity?.takeIf { it.isNotBlank() }?.let { fingerprint(topology + it) }
            return MasqueNetwork(fingerprint(topology + listOf(handle, durable.orEmpty())), durable)
        }
    }
}

internal interface MasqueProtection {
    fun seal(data: ByteArray): ByteArray
    fun open(blob: ByteArray): ByteArray
}

/** A replaceable hint, never a credential store. Keep registration and active probes outside the lock. */
internal class MasqueStrategyCache(
    private val file: File,
    private val protection: MasqueProtection,
    internal val clock: () -> Long = System::currentTimeMillis,
    // Require a platform-specific atomic replacement. File.renameTo cannot overwrite on Windows.
    private val install: (File, File) -> Unit
) {
    companion object {
        const val TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val LIMIT = 64
        private const val SCHEMA = 1
        private const val MAGIC = 0x4d534351
        private const val MAX_BYTES = 65536
        private val writers = Mutex()
        private val keyPattern = Regex("[0-9a-f]{64}")
    }

    private val guard = File(file.path + ".lock")
    // Non-secret opt-out marker. Updating unrelated app preferences cannot turn reuse back on.
    private val disabled = File(file.path + ".off")
    fun enabled() = try { !disabled.exists() } catch (_: Exception) { false }

    internal class Ticket(
        val key: String, val epoch: String, val revision: String?,
        val candidate: MasqueChoice?, val checkedAt: Long?, val latency: Int?
    )
    private class Entry(val key: String, val revision: String, val choice: MasqueChoice, val time: Long, val ms: Int)
    private class Book(val epoch: String = "", val entries: MutableList<Entry> = mutableListOf())

    private suspend fun <T> transaction(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        writers.withLock {
            val dir = requireNotNull(file.parentFile)
            check(dir.isDirectory || dir.mkdirs())
            RandomAccessFile(guard, "rw").use { handle ->
                val channel = handle.channel
                var attempts = 0
                var lock = channel.tryLock()
                while (lock == null) {
                    check(++attempts <= 40)
                    delay(25)
                    lock = channel.tryLock()
                }
                try {
                    currentCoroutineContext().ensureActive()
                    block()
                } finally {
                    lock.release()
                }
            }
        }
    }

    private fun decode(bytes: ByteArray, now: Long): Book {
        require(bytes.size in 1..MAX_BYTES)
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt() == MAGIC && input.readInt() == SCHEMA)
            val book = Book(input.readUTF().also { require(it.isEmpty() || it.length == 36) })
            val count = input.readInt()
            require(count in 0..LIMIT)
            val seen = mutableSetOf<String>()
            fun address() = MasqueEdge(input.readUTF(), input.readInt())
            repeat(count) {
                val key = input.readUTF()
                require(keyPattern.matches(key) && seen.add(key))
                val revision = input.readUTF().also { require(it.length == 36) }
                val time = input.readLong()
                val ms = input.readInt()
                require(time > 0 && ms in 1..30000)
                val format = MasqueExporter.Format.valueOf(input.readUTF())
                val http = MasqueExporter.Http.valueOf(input.readUTF())
                require(format == MasqueExporter.Format.NF_CORE)
                val primary = address()
                val fallback = if (http == MasqueExporter.Http.AUTO) address() else null
                val choice = MasqueChoice(format, http, primary, fallback, input.readUTF())
                MasqueExporter.validate(choice.settings())
                if (time <= now && now - time < TTL_MS) book.entries += Entry(key, revision, choice, time, ms)
            }
            require(input.read() == -1)
            return book
        }
    }

    private fun read(): Book {
        if (!file.exists()) return Book()
        // Actual filesystem/keystore errors bypass the cache, never fail an otherwise valid tunnel.
        val bytes = file.inputStream().use {
            val size = it.channel.size()
            if (size !in 1L..MAX_BYTES.toLong()) return Book()
            ByteArray(size.toInt()).also { blob -> DataInputStream(it).readFully(blob) }
        }
        val clear = try { protection.open(bytes) } catch (_: CorruptMasqueCache) { return Book() }
        return try {
            decode(clear, clock())
        } catch (_: Exception) {
            Book()
        } finally {
            clear.fill(0)
        }
    }

    private suspend fun write(book: Book) {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(SCHEMA)
            out.writeUTF(book.epoch)
            out.writeInt(book.entries.size)
            fun writeAddress(edge: MasqueEdge) {
                out.writeUTF(edge.ip)
                out.writeInt(edge.port)
            }
            for (entry in book.entries) {
                out.writeUTF(entry.key)
                out.writeUTF(entry.revision)
                out.writeLong(entry.time)
                out.writeInt(entry.ms)
                with(entry.choice) {
                    out.writeUTF(format.name)
                    out.writeUTF(http.name)
                    writeAddress(address)
                    fallback?.let { writeAddress(it) }
                    out.writeUTF(sni)
                }
            }
        }
        val clear = buffer.toByteArray()
        val blob = try { protection.seal(clear) } finally { clear.fill(0) }
        require(blob.size in 1..MAX_BYTES)
        val temp = File.createTempFile(".masque-cache-", ".tmp", file.parentFile)
        try {
            FileOutputStream(temp).use { stream ->
                stream.write(blob)
                stream.fd.sync()
            }
            currentCoroutineContext().ensureActive()
            install(temp, file)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    suspend fun lookup(account: MasqueAccount, network: MasqueNetwork, policy: String,
                       candidates: List<MasqueCandidate>): Ticket? {
        val scope = network.durable ?: return null
        if (!enabled() || candidates.isEmpty()) return null
        return transaction {
            if (!enabled()) return@transaction null
            val book = read()
            val key = fingerprint(listOf("masque-v1", scope, account.deviceId, account.serverPublicKeyDer,
                account.ipv4, account.ipv6, account.server, account.port.toString(), policy) +
                candidates.map { it.choice.format.name + "|" + it.choice.label() })
            val entry = book.entries.firstOrNull { it.key == key }
            // Always reconstruct the probe from a currently admitted candidate.
            val match = candidates.firstOrNull { it.choice == entry?.choice }?.choice
            Ticket(key, book.epoch, entry?.revision, match, entry?.time, entry?.ms)
        }
    }

    suspend fun remember(ticket: Ticket, choice: MasqueChoice, ms: Int, time: Long): Boolean {
        require(ms in 1..30000 && choice.format == MasqueExporter.Format.NF_CORE)
        MasqueExporter.validate(choice.settings())
        return update(ticket, Entry(ticket.key, UUID.randomUUID().toString(), choice, time, ms))
    }

    suspend fun invalidate(ticket: Ticket) = update(ticket, null)

    private suspend fun update(ticket: Ticket, entry: Entry?): Boolean = transaction {
        if (!enabled()) return@transaction false
        val book = read()
        val old = book.entries.firstOrNull { it.key == ticket.key }
        // An earlier probe may have finished after a clear or another writer. Never resurrect it.
        if (book.epoch != ticket.epoch || old?.revision != ticket.revision) return@transaction false
        if (old != null) book.entries.remove(old)
        if (entry != null) {
            val now = clock()
            if (entry.time !in 1..now || now - entry.time >= TTL_MS) return@transaction false
            book.entries += entry
            if (book.entries.size > LIMIT) book.entries.removeAt(book.entries.indices.minBy { book.entries[it].time })
        }
        write(book)
        true
    }

    suspend fun clear() = transaction { write(Book(UUID.randomUUID().toString())) }

    suspend fun setEnabled(value: Boolean) = transaction {
        if (value) check(!disabled.exists() || disabled.delete())
        else check(disabled.exists() || disabled.createNewFile())
    }
}

internal class CorruptMasqueCache : Exception()

internal suspend fun <T> optionalCache(block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
} catch (_: LinkageError) {
    null
}
