package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import java.util.Base64

/** Subscription matching is one-to-one. Prefer exact connection identity,
 * then unambiguous same-name/same-protocol updates. Never use endpoint alone.
 */
internal object SubscriptionRefreshPolicy {
    data class Prepared(val beans: List<AbstractBean>, val duplicates: List<String>)
    data class Entry(val bean: AbstractBean, val previous: ProxyEntity?)
    data class Plan(val entries: List<Entry>, val removed: List<ProxyEntity>)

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
        return kind(bean) + ":" + Base64.getEncoder().encodeToString(KryoConverters.serialize(copy))
    }

    fun preserveLocalOptions(old: AbstractBean, incoming: AbstractBean) {
        incoming.customOutboundJson = old.customOutboundJson
        incoming.customConfigJson = old.customConfigJson
        if (old is NaiveBean && incoming is NaiveBean) incoming.memoryProfile = old.memoryProfile
    }

    fun prepare(incoming: List<AbstractBean>, deduplicate: Boolean): Prepared {
        val seen = hashSetOf<String>()
        val duplicates = mutableListOf<String>()
        val retained = incoming.filter { bean ->
            val keep = !deduplicate || seen.add(key(bean, false))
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
        fun matchUnique(oldKey: (Int) -> String, newKey: (Int) -> String) {
            val oldGroups = available.groupBy(oldKey)
            val newGroups = incoming.indices.filter { assignments[it] == null }.groupBy(newKey)
            for ((key, indices) in newGroups) {
                val candidates = oldGroups[key].orEmpty()
                if (indices.size == 1 && candidates.size == 1) assign(indices.single(), candidates.single())
            }
        }
        matchUnique({ oldKeys[it] }, { newKeys[it] })
        // A provider often rotates credentials or endpoint under a stable name.
        // Never transfer IDs/overrides across distinct protocol families.
        matchUnique({ kind(old[it].requireBean()) + "\u0000" + oldNames[it] },
            { kind(incoming[it]) + "\u0000" + newNames[it] })

        return Plan(incoming.mapIndexed { index, bean -> Entry(bean, assignments[index]) },
            available.sorted().map { old[it] })
    }
}
