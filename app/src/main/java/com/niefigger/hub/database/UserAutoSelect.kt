package com.niefigger.hub.database

import com.niefigger.hub.fmt.internal.AutoSelectSettings
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID
import org.json.JSONObject

internal enum class UserStrategy { leastPing, leastLoad, random, roundRobin }
internal enum class UserMonitor { NONE, OBSERVATORY, BURST }
internal enum class UserChoice { MANUAL, AUTOMATIC, EXCLUDED }

/** The connection digest guards against name-only refresh matches. It is never a lookup key. */
internal data class UserMember(val uuid: UUID, val digest: String, val choice: UserChoice)

internal data class UserPolicy(
    val strategy: UserStrategy,
    val monitor: UserMonitor = UserMonitor.NONE,
    val observerSettings: String = "{}",
    val loadSettings: String = "{}",
    val includeNew: Boolean = false,
) {
    fun validate(tags: Set<String>): String? {
        fun settings(raw: String): JSONObject {
            require(raw.length <= 16384)
            AutoSelectValidator.checkJson(raw)
            return JSONObject(raw)
        }
        AutoSelectSettings.load(JSONObject().put("type", strategy.name).put("settings", settings(loadSettings)))
        val options = settings(observerSettings)
        if (monitor == UserMonitor.NONE) {
            require(strategy in setOf(UserStrategy.random, UserStrategy.roundRobin) && options.length() == 0)
            return null
        }
        val observer = AutoSelectSettings.observer(monitor.name, options, tags)
        return observer["connectivity_outbound"] as String?
    }
}

/** Internal storage format only. Not a Parcelable, link, outbound or backup import type. */
internal data class UserAutoSelect(val policy: UserPolicy, val members: List<UserMember>) {
    fun validate(): String? = AutoSelectValidator.checked {
        require(members.size <= MAX_MEMBERS)
        require(members.map { it.uuid }.distinct().size == members.size)
        require(members.all { it.digest.matches(DIGEST) && it.uuid != UUID(0, 0) })
        policy.validate(members.filterNot { it.choice == UserChoice.EXCLUDED }.map { it.uuid.toString() }.toSet())
    }

    fun encode(): ByteArray {
        validate()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeUTF(policy.strategy.name)
            out.writeUTF(policy.monitor.name)
            out.writeUTF(policy.observerSettings)
            out.writeUTF(policy.loadSettings)
            out.writeBoolean(policy.includeNew)
            out.writeInt(members.size)
            for (member in members) {
                out.writeLong(member.uuid.mostSignificantBits)
                out.writeLong(member.uuid.leastSignificantBits)
                out.writeUTF(member.digest)
                out.writeUTF(member.choice.name)
            }
        }
        return bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    companion object {
        const val MAX_MEMBERS = 1024
        private const val VERSION = 1
        private const val MAX_BYTES = 256 * 1024
        private val DIGEST = Regex("[0-9a-f]{64}")

        fun decode(bytes: ByteArray): UserAutoSelect = AutoSelectValidator.checked {
            require(bytes.size in 1..MAX_BYTES)
            DataInputStream(bytes.inputStream()).use { input ->
                require(input.readInt() == VERSION)
                val policy = UserPolicy(UserStrategy.valueOf(input.readUTF()), UserMonitor.valueOf(input.readUTF()),
                    input.readUTF(), input.readUTF(), input.readUnsignedByte().also { require(it <= 1) } == 1)
                val size = input.readInt().also { require(it in 0..MAX_MEMBERS) }
                val members = List(size) {
                    UserMember(UUID(input.readLong(), input.readLong()), input.readUTF(), UserChoice.valueOf(input.readUTF()))
                }
                require(input.read() == -1)
                UserAutoSelect(policy, members).also { it.validate() }
            }
        }
    }
}
