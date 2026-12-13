package com.niefigger.hub.database

import com.niefigger.hub.GroupType
import com.niefigger.hub.util.encoding.Base64Codec
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray

/** A local owner is never a generic Parcel, share link or provider outbound.
 * SHA-256 detects corruption, not authenticity. Treat all decoded fields as untrusted. */
internal object SelectionBackup {
    const val SECTION = "userSelectionsV1"
    private const val MAX = 4096
    private const val RECORD = 384 * 1024
    private const val TOTAL = 32 * 1024 * 1024
    private const val MAGIC = 0x4e465301

    class Decoded(val logical: List<ProxyEntity>, val owners: List<UserAutoSelectRow>)
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun sourceKey(group: ProxyGroup) =
        hash(requireNotNull(group.subscription).link.orEmpty().toByteArray())

    fun encode(profiles: List<ProxyEntity>, groups: List<ProxyGroup>, owners: List<UserAutoSelectRow>): List<String> {
        require(owners.size <= MAX)
        val logical = profiles.filter { it.type == ProxyEntity.TYPE_USER_AUTO_SELECT }.associateBy { it.id }
        val sources = groups.associateBy { it.id }
        val rows = profiles.groupBy { it.groupId }
        val duplicates = mutableMapOf<Long, Set<UUID>>()
        require(owners.mapNotNull { it.logicalId }.toSet() == logical.keys)
        var left = TOTAL
        val result = owners.map { row ->
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                out.writeInt(MAGIC)
                out.writeLong(row.id)
                out.writeUTF(row.uuid)
                out.writeLong(row.revision)
                out.writeLong(row.sourceId ?: 0)
                row.sourceId?.let { id -> out.write(sourceKey(sources.getValue(id))) }
                out.writeLong(row.logicalId ?: 0)
                val profile = row.logicalId?.let { logical.getValue(it) }
                if (profile != null) {
                    out.writeUTF(profile.uuid)
                    out.writeLong(profile.groupId)
                    out.writeLong(profile.userOrder)
                    out.writeUTF(profile.selectionName ?: "")
                }
                out.writeLong(profile?.tx ?: row.tx)
                out.writeLong(profile?.rx ?: row.rx)
                out.writeInt(row.definition.size)
                out.write(row.definition)
                // Preserve existing ambiguous references, reject newly introduced collisions.
                val repeated = row.sourceId?.let { source ->
                    duplicates.getOrPut(source) { rows[source].orEmpty().mapNotNull {
                        UserSelectionSnapshot.identity(it.uuid)
                    }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys }
                }.orEmpty()
                val ambiguous = UserAutoSelect.decode(row.definition).members.filter { it.uuid in repeated }
                out.writeInt(ambiguous.size)
                ambiguous.forEach { out.writeUTF(it.uuid.toString()) }
            }
            val data = buffer.toByteArray()
            val record = Base64Codec.encodeUrlWithoutPadding(hash(data) + data)
            require(record.length <= RECORD && record.length <= left)
            left -= record.length
            record
        }
        if (result.isNotEmpty()) decode(JSONArray(result), profiles.filter { it.id !in logical }, groups)
        return result
    }

    fun decode(records: JSONArray, physical: List<ProxyEntity>, groups: List<ProxyGroup>): Decoded {
        require(records.length() in 1..MAX)
        val byGroup = groups.associateBy { it.id }
        val profiles = physical.groupBy { it.groupId }
        val physicalKeys = physical.mapNotNullTo(hashSetOf()) { UserSelectionSnapshot.identity(it.uuid) }
        val ids = physical.mapTo(hashSetOf()) { it.id }
        val keys = hashSetOf<UUID>()
        val references = hashSetOf<UUID>()
        val rowIds = hashSetOf<Long>()
        val logical = arrayListOf<ProxyEntity>()
        val owners = arrayListOf<UserAutoSelectRow>()
        val snapshots = mutableMapOf<Long, UserSelectionSnapshot>()
        val counts = mutableMapOf<Long, Map<UUID, Int>>()
        var left = TOTAL
        for (i in 0 until records.length()) try {
            val record = records.get(i) as String
            require(record.length in 44..minOf(RECORD, left))
            left -= record.length
            val bytes = Base64Codec.decodeUrl(record)
            require(Base64Codec.encodeUrlWithoutPadding(bytes) == record)
            val data = bytes.copyOfRange(32, bytes.size)
            require(MessageDigest.isEqual(bytes.copyOf(32), hash(data)))
            DataInputStream(ByteArrayInputStream(data)).use { input ->
                require(input.readInt() == MAGIC)
                val id = input.readLong()
                val uuid = input.readUTF()
                val key = requireNotNull(UserSelectionSnapshot.identity(uuid))
                require(uuid == key.toString() && keys.add(key) && key !in physicalKeys)
                require(id in 1 until Long.MAX_VALUE && rowIds.add(id))
                val revision = input.readLong()
                require(revision in 1 until Long.MAX_VALUE)
                val source = input.readLong().also { require(it >= 0) }
                val group = byGroup[source]
                if (source != 0L) {
                    val expected = ByteArray(32).also(input::readFully)
                    if (group != null) require(group.type == GroupType.SUBSCRIPTION &&
                        MessageDigest.isEqual(expected, sourceKey(group)))
                }
                val proxyId = input.readLong().also { require(it in 0 until Long.MAX_VALUE) }
                val profile = if (proxyId == 0L) null else {
                    require(ids.add(proxyId) && input.readUTF() == uuid)
                    val target = byGroup.getValue(input.readLong())
                    require(target.type == GroupType.BASIC && target.frontProxy <= 0 && target.landingProxy <= 0)
                    val order = input.readLong().also { require(it in 0 until Long.MAX_VALUE) }
                    val name = input.readUTF()
                    require(name.length <= 128 && name.none { it.isISOControl() })
                    ProxyEntity(id = proxyId, groupId = target.id, userOrder = order, uuid = uuid,
                        type = ProxyEntity.TYPE_USER_AUTO_SELECT, selectionName = name.ifEmpty { null })
                }
                val tx = input.readLong()
                val rx = input.readLong()
                require(tx >= 0 && rx >= 0)
                if (profile != null) { profile.tx = tx; profile.rx = rx; logical.add(profile) }
                val size = input.readInt()
                require(size in 1..minOf(input.available(), 256 * 1024))
                val definition = ByteArray(size).also(input::readFully)
                val model = UserAutoSelect.decode(definition)
                require(model.encode().contentEquals(definition))
                references.addAll(model.members.map { it.uuid })
                val n = input.readInt()
                require(n in 0..model.members.size)
                val ambiguous = List(n) { UUID.fromString(input.readUTF()) }
                require(input.available() == 0)
                if (group != null) {
                    val rows = profiles[source].orEmpty()
                    val frequency = counts.getOrPut(source) { rows.mapNotNull {
                        UserSelectionSnapshot.identity(it.uuid)
                    }.groupingBy { it }.eachCount() }
                    require(ambiguous == model.members.map { it.uuid }.filter { (frequency[it] ?: 0) > 1 })
                    // Never promote changed, missing, incompatible or excluded entries.
                    if (!group.isSelector && group.frontProxy <= 0 && group.landingProxy <= 0)
                        snapshots.getOrPut(source) { UserSelectionSnapshot(group, rows) }.resolve(model)
                }
                owners.add(UserAutoSelectRow(id, uuid, group?.id, revision, definition,
                    if (profile == null) tx else 0L, if (profile == null) rx else 0L, profile?.id))
            }
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid Auto Select backup record ${i + 1}")
        }
        require(keys.none { it in references }) { "Nested Auto Select reference" }
        return Decoded(logical, owners)
    }
}
