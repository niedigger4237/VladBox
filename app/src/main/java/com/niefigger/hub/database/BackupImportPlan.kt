package com.niefigger.hub.database

import com.niefigger.hub.fmt.internal.AutoSelectAdmission
import android.os.Parcel
import com.niefigger.hub.GroupType
import com.niefigger.hub.database.preference.KeyValuePair
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.ManagedDnsRules
import org.json.JSONObject
import java.io.Reader
import java.nio.ByteBuffer
import com.niefigger.hub.util.encoding.Base64Codec

/** Decode all selected sections before stopping the service or touching DBs.
 * A null section means preserve it; an empty list means explicitly replace it.
 */
internal data class BackupImportPlan(
    val profiles: List<ProxyEntity>?,
    val groups: List<ProxyGroup>?,
    val legacyRules: List<RuleEntity>?,
    val routingBackup: RouteProfiles.Backup?,
    val legacyDnsRules: String?,
    val settings: List<KeyValuePair>?,
    val assets: BackupAssets.Snapshot? = null,
    val selections: List<UserAutoSelectRow> = emptyList(),
    val ruleIdentities: List<ProxyEntity>? = null,
) {
    companion object {
        internal const val MAX_FILE_CHARS = 64 * 1024 * 1024
        private const val MAX_RECORD_CHARS = 16 * 1024 * 1024

        fun readBounded(reader: Reader, limit: Int = MAX_FILE_CHARS): String {
            val result = StringBuilder()
            val buffer = CharArray(8192)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                require(count <= limit - result.length) { "Backup file exceeds size limit" }
                result.append(buffer, 0, count)
            }
            return result.toString()
        }

        fun validateEnvelope(content: JSONObject) {
            val version = content.opt("version")
            require(version is Number && version.toDouble() in setOf(1.0, 2.0)) { "Unsupported backup version" }
            require(content.has(SelectionBackup.SECTION) == (version.toDouble() == 2.0))
            if (content.has(SelectionBackup.SECTION)) {
                require(content.has("profiles") && (content.optJSONArray(SelectionBackup.SECTION)?.length() ?: 0) in 1..4096)
            }
            require(content.has("profiles") || content.has("rules") || content.has("settings") || content.has("assetsV1")) {
                "Backup contains no supported sections"
            }
            require(content.has("profiles") == content.has("groups")) { "Profiles and groups must be paired" }
        }

        private fun <T> records(content: JSONObject, name: String, decode: (Parcel) -> T): List<T> {
            val array = content.getJSONArray(name)
            return List(array.length()) { index ->
                // Do not include the record's contents (credentials) in errors.
                try {
                    val encoded = array.get(index) as? String ?: error("Invalid record")
                    require(encoded.isNotBlank() && encoded.length <= MAX_RECORD_CHARS)
                    val bytes = Base64Codec.decodeUrl(encoded)
                    require(bytes.isNotEmpty())
                    val parcel = Parcel.obtain()
                    try {
                        parcel.unmarshall(bytes, 0, bytes.size)
                        parcel.setDataPosition(0)
                        val item = decode(parcel)
                        require(parcel.dataAvail() == 0) { "Trailing parcel data" }
                        item
                    } finally {
                        parcel.recycle()
                    }
                } catch (_: Exception) {
                    throw IllegalArgumentException("Invalid backup section $name, record ${index + 1}")
                }
            }
        }

        fun decode(content: JSONObject, profile: Boolean, rule: Boolean, setting: Boolean,
                   assets: Boolean = false): BackupImportPlan {
            validateEnvelope(content)
            require(profile || rule || setting || assets) { "Select at least one backup section" }
            val readGraph = profile || (rule && content.has(SelectionBackup.SECTION))
            var owners = emptyList<UserAutoSelectRow>()
            var profiles = if (readGraph) records(content, "profiles") {
                KryoConverters.deserializeBackup(ProxyEntity(), it.createByteArray()).also { p -> p.requireBean() }
            } else null
            val groups = if (readGraph) records(content, "groups") {
                KryoConverters.deserializeBackup(ProxyGroup(), it.createByteArray())
            } else null
            if (profiles != null && groups != null) {
                validateIds(profiles.map { it.id }, false, "profiles")
                validateIds(groups.map { it.id }, false, "groups")
                require(groups.all { it.type == GroupType.BASIC ||
                    (it.type == GroupType.SUBSCRIPTION && it.subscription != null) }) { "Invalid backup group type" }
                validateRuntimeAdmission(profiles, groups)
                if (content.has(SelectionBackup.SECTION)) {
                    val decoded = SelectionBackup.decode(content.getJSONArray(SelectionBackup.SECTION), profiles, groups)
                    owners = decoded.owners
                    profiles = profiles + decoded.logical
                }
                BackupProfileGraph.validate(profiles, groups)
            }
            val routing = if (rule && content.has("routingProfilesV1"))
                RouteProfiles.decodeBackup(content.getJSONObject("routingProfilesV1").toString()) else null
            // Validate the legacy representation too if it will actually be used.
            val legacy = if (rule && routing == null) records(content, "rules") {
                ParcelizeBridge.createRule(it)
            }.also { validateIds(it.map { row -> row.id }, true, "rules") } else null
            val dns = if (legacy != null && content.has("dnsRulesV1")) {
                content.getJSONArray("dnsRulesV1").toString().also { ManagedDnsRules.decode(it) }
            } else null
            // Older backups without a DNS section preserve the current DNS rules.
            routing?.profiles?.forEach { snapshot -> snapshot.rules.forEach(BackupRoutePolicy::validateRule) }
            legacy?.forEach(BackupRoutePolicy::validateRule)
            val settings = if (setting) records(content, "settings") {
                KeyValuePair.CREATOR.createFromParcel(it).also { row -> validateSetting(row) }
            }.also { rows ->
                require(rows.map { it.key }.distinct().size == rows.size) { "Duplicate backup settings" }
                BackupRuntimePolicy.validate(rows)
            } else null
            return BackupImportPlan(profiles.takeIf { profile }, groups.takeIf { profile }, legacy, routing, dns, settings,
                if (assets) BackupAssets.decode(content.getJSONObject("assetsV1")) else null,
                if (profile) owners else emptyList(), profiles.takeUnless { profile })
        }

        // Validate every decoded row before any restore transaction starts.
        internal fun validateRuntimeAdmission(profiles: List<ProxyEntity>, groups: List<ProxyGroup> = emptyList()) {
            val byId = groups.associateBy { it.id }
            profiles.forEach { AutoSelectAdmission.checkStored(it.requireBean(), byId[it.groupId]) }
        }

        internal fun validateIds(ids: List<Long>, allowZero: Boolean, section: String) {
            require(ids.all { it > 0 || (allowZero && it == 0L) }) { "Invalid IDs in $section" }
            val assigned = ids.filter { it != 0L }
            require(assigned.distinct().size == assigned.size) { "Duplicate IDs in $section" }
        }

        @Suppress("DEPRECATION")
        internal fun validateSetting(row: KeyValuePair) {
            require(row.key.isNotBlank())
            val data = row.value
            when (row.valueType) {
                KeyValuePair.TYPE_UNINITIALIZED -> require(data.isEmpty())
                KeyValuePair.TYPE_BOOLEAN -> require(data.size == 1 && data[0].toInt() in 0..1)
                KeyValuePair.TYPE_FLOAT, KeyValuePair.TYPE_INT -> require(data.size == 4)
                KeyValuePair.TYPE_LONG -> require(data.size == 8)
                KeyValuePair.TYPE_STRING -> Unit
                KeyValuePair.TYPE_STRING_SET -> {
                    val buffer = ByteBuffer.wrap(data)
                    while (buffer.hasRemaining()) {
                        require(buffer.remaining() >= 4)
                        val length = buffer.int
                        require(length in 0..buffer.remaining())
                        buffer.position(buffer.position() + length)
                    }
                }
                else -> error("Unknown backup setting type")
            }
        }
    }
}
