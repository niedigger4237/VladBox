package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.tuic.TuicBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.util.encoding.Base64Codec

/** Subscription matching is one-to-one. Prefer exact connection identity,
 * then unambiguous same-name/same-protocol updates. Never use endpoint alone.
 */
internal object SubscriptionRefreshPolicy {
    data class Prepared(val beans: List<AbstractBean>, val duplicates: List<String>)
    data class Entry(val bean: AbstractBean, val previous: ProxyEntity?)
    data class Plan(val entries: List<Entry>, val removed: List<ProxyEntity>) {
        // A flat or incomplete response must not silently replace an explicit group.
        val removesAutoSelect: Boolean
            get() = removed.any { it.type == ProxyEntity.TYPE_AUTO_SELECT }
    }

    private fun kind(bean: AbstractBean): String = bean.javaClass.name + when (bean) {
        is VMessBean -> if (bean.isVLESS) ":vless" else ":vmess"
        is HysteriaBean -> ":${bean.protocolVersion}"
        is TuicBean -> ":${bean.protocolVersion}"
        is SOCKSBean -> ":${bean.protocol}"
        is WireGuardBean -> if (bean.isAmnezia) ":awg" else ":wg"
        else -> ""
    }

    private fun key(bean: AbstractBean, ignoreLocal: Boolean): String {
        // Clone instead of toggling AbstractBean's transient serializeWithoutName
        // flag on an object shared with another thread.
        val copy = bean.clone()
        copy.name = ""
        if (ignoreLocal) {
            copy.customOutboundJson = ""
            copy.customConfigJson = ""
            if (copy is NaiveBean) copy.memoryProfile = "automatic"
        }
        return kind(bean) + ":" + Base64Codec.encode(KryoConverters.serialize(copy))
    }

    fun preserveLocalOptions(old: AbstractBean, incoming: AbstractBean) {
        incoming.customOutboundJson = old.customOutboundJson
        incoming.customConfigJson = old.customConfigJson
        if (old is NaiveBean && incoming is NaiveBean) incoming.memoryProfile = old.memoryProfile
    }

    /** Update the existing row, not a replacement: ID, UUID and cumulative
     * traffic survive. A previous latency result only describes the old
     * effective connection, not the provider's new endpoint or credentials. */
    fun applyMatchedUpdate(entity: ProxyEntity, incoming: AbstractBean): Boolean {
        if (incoming is AutoSelectBean) AutoSelectValidator.validate(incoming)
        val old = entity.requireBean()
        preserveLocalOptions(old, incoming)
        com.niefigger.hub.fmt.internal.AutoSelectAdmission.checkProfile(incoming)
        if (KryoConverters.serialize(old).contentEquals(KryoConverters.serialize(incoming))) return false
        if (key(old, false) != key(incoming, false)) {
            entity.status = 0
            entity.ping = 0
            entity.error = null
        }
        entity.putBean(incoming)
        return true
    }

    // Existing rows do not store the provider's original name separately.
    // Treat a generated-looking numeric suffix as part of a name family.
    private val generatedSuffix = Regex("""(?: \([1-9][0-9]*\))+$""")
    private fun family(bean: AbstractBean, name: String): String =
        kind(bean) + "\u0000" + name.replace(generatedSuffix, "")

    fun prepare(incoming: List<AbstractBean>, deduplicate: Boolean): Prepared {
        val seen = hashSetOf<String>()
        val duplicates = mutableListOf<String>()
        val retained = incoming.filter { bean ->
            if (bean is AutoSelectBean) AutoSelectValidator.validate(bean)
            // Two independent Xray documents may have the same internal tag, settings
            // and endpoints but different provider labels. Physical dedup is not group identity.
            val keep = bean is AutoSelectBean || !deduplicate || seen.add(key(bean, false))
            if (!keep) duplicates.add(bean.displayName())
            keep
        }
        // Reserve original names, so a generated suffix never steals a name
        // explicitly supplied by the provider later in the document.
        val reserved = retained.map { it.displayName() }.toSet()
        val used = hashSetOf<String>()
        val nextSuffix = hashMapOf<String, Int>()
        for (bean in retained) {
            val base = bean.displayName()
            if (used.add(base)) continue
            var suffix = nextSuffix[base] ?: 1
            var candidate: String
            do { candidate = "$base (${suffix++})" } while (candidate in reserved || !used.add(candidate))
            nextSuffix[base] = suffix
            bean.name = candidate
        }
        return Prepared(retained, duplicates)
    }

    fun match(old: List<ProxyEntity>, incoming: List<AbstractBean>): Plan {
        require(old.map { it.groupId }.distinct().size <= 1)
        val oldKeys = old.map { key(it.requireBean(), true) }
        val newKeys = incoming.map { key(it, true) }
        val oldNames = old.map { it.displayName() }
        val newNames = incoming.map { it.displayName() }
        val available = old.indices.toMutableSet()
        val assignments = arrayOfNulls<ProxyEntity>(incoming.size)
        fun assign(newIndex: Int, oldIndex: Int) {
            assignments[newIndex] = old[oldIndex]
            available.remove(oldIndex)
        }

        // Pair exact configuration + name first, including identical duplicates.
        val exact = old.indices.groupBy { oldKeys[it] to oldNames[it] }
            .mapValues { (_, indexes) -> java.util.ArrayDeque(indexes) }
        for (i in incoming.indices) {
            val candidates = exact[newKeys[i] to newNames[i]] ?: continue
            val index = candidates.pollFirst() ?: continue
            assign(i, index)
        }

        // Preserve IDs through rename only if remaining configuration identity
        // is unique on both sides. Ambiguous duplicates do not guess.
        val oldFrequency = oldKeys.groupingBy { it }.eachCount()
        val newFrequency = newKeys.groupingBy { it }.eachCount()
        fun matchUnique(oldKey: (Int) -> String, newKey: (Int) -> String) {
            val oldGroups = available.groupBy(oldKey)
            val newGroups = incoming.indices.filter { assignments[it] == null }.groupBy(newKey)
            for ((key, indices) in newGroups) {
                val candidates = oldGroups[key].orEmpty()
                if (indices.size == 1 && candidates.size == 1) {
                    val i = indices.single()
                    // Removing already matched siblings must not turn an ambiguous
                    // provider rename into an apparently unique match.
                    if (incoming[i] is AutoSelectBean &&
                        (oldFrequency[key] != 1 || newFrequency[key] != 1)) continue
                    assign(i, candidates.single())
                }
            }
        }
        // Tags are document-local. Use them across refreshes only when unique in
        // the entire source on both sides. Never match an arbitrary array position.
        fun groupTag(bean: AbstractBean) = (bean as? AutoSelectBean)?.let {
            org.json.JSONObject(it.definition).getString("tag")
        }
        val oldTags = old.map { groupTag(it.requireBean()) }
        val newTags = incoming.map(::groupTag)
        val prior = oldTags.indices.filter { oldTags[it] != null }.groupBy { oldTags[it] }
        val next = newTags.indices.filter { newTags[it] != null }.groupBy { newTags[it] }
        for ((tag, indices) in next) {
            val previous = prior[tag] ?: continue
            if (indices.size == 1 && previous.size == 1) {
                val i = indices.single()
                val j = previous.single()
                // A reused tag alone cannot establish continuity after a simultaneous
                // rename and endpoint change. Exact renames are handled below.
                if (assignments[i] == null && j in available && newNames[i] == oldNames[j]) assign(i, j)
                continue
            }
            // Different documents often reuse a generic balancer tag. When two
            // named groups exchange endpoints, counters stay with their groups.
            val byName = previous.groupBy { family(old[it].requireBean(), oldNames[it]) }
            for ((name, entries) in indices.groupBy { family(incoming[it], newNames[it]) }) {
                val i = entries.singleOrNull() ?: continue
                val j = byName[name]?.singleOrNull() ?: continue
                if (assignments[i] == null && j in available && newNames[i] == oldNames[j]) assign(i, j)
            }
        }
        matchUnique({ oldKeys[it] }, { newKeys[it] })
        // A provider often rotates credentials or endpoint under a stable name.
        // Never transfer IDs/overrides across distinct protocol families.
        // Generated suffixes are order-dependent. Two unmatched entries
        // named A and A (1) may both have rotated and swapped positions.
        // A unique displayed name alone is not sufficient in that case.
        val remainingOld = available.groupBy { family(old[it].requireBean(), oldNames[it]) }
        val remainingNew = incoming.indices.filter { assignments[it] == null }
            .groupBy { family(incoming[it], newNames[it]) }
        for ((family, indices) in remainingNew) {
            val candidates = remainingOld[family].orEmpty()
            if (indices.size != 1 || candidates.size != 1) continue
            val i = indices.single()
            val j = candidates.single()
            if (newTags[i] == null && oldTags[j] == null && newNames[i] == oldNames[j]) assign(i, j)
        }

        return Plan(incoming.mapIndexed { index, bean -> Entry(bean, assignments[index]) },
            available.sorted().map { old[it] })
    }
}
