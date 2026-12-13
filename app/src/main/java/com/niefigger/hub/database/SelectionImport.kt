package com.niefigger.hub.database

import com.niefigger.hub.GroupType

internal data class SelectionImport(
    val strategy: UserStrategy = UserStrategy.leastPing,
    val includeNew: Boolean = false,
    val alongsideProvider: Boolean = false,
) {
    fun policy() = UserPolicy(strategy, UserMonitor.OBSERVATORY,
        """{"probeURL":"https://www.gstatic.com/generate_204","probeInterval":"3m","timeout":"3s","enableConcurrency":true,"parallelism":4}""",
        includeNew = includeNew)

    fun destination(groups: List<ProxyGroup>) = groups.firstOrNull {
        it.type == GroupType.BASIC && !it.isSelector && it.frontProxy <= 0 && it.landingProxy <= 0
    }

    fun label(source: ProxyGroup): String {
        val title = safeSelectionLabel(source.name.orEmpty()).trim().take(110).trimEnd { it.isHighSurrogate() }
        return if (title.isEmpty()) "Auto Select" else "Auto Select · $title"
    }

    fun plan(source: ProxyGroup, rows: List<ProxyEntity>, existing: Boolean): ImportPlan {
        if (existing) return ImportPlan(ImportOutcome.EXISTS)
        if (!alongsideProvider && rows.any { it.type == ProxyEntity.TYPE_AUTO_SELECT })
            return ImportPlan(ImportOutcome.PROVIDER)
        if (source.isSelector || source.frontProxy > 0 || source.landingProxy > 0)
            return ImportPlan(ImportOutcome.SOURCE)
        val choices = UserSelectionSnapshot(source, rows).choices().filter { it.automatic }
        val unique = choices.groupingBy { it.digest }.eachCount()
        val members = choices.filter { unique[it.digest] == 1 }.map {
            UserMember(it.uuid, it.digest, UserChoice.AUTOMATIC)
        }
        if (members.isEmpty()) return ImportPlan(ImportOutcome.EMPTY)
        if (members.size > UserAutoSelect.MAX_MEMBERS) return ImportPlan(ImportOutcome.LIMIT)
        return ImportPlan(ImportOutcome.CREATED, UserAutoSelect(policy(), members).also { it.validate() })
    }
}

internal enum class ImportOutcome { CREATED, EXISTS, PROVIDER, SOURCE, EMPTY, LIMIT, FAILED }
internal class ImportPlan(val outcome: ImportOutcome, val model: UserAutoSelect? = null)
internal class ImportedSelection(val outcome: ImportOutcome, val profile: ProxyEntity? = null,
    val newGroup: ProxyGroup? = null, val count: Int = 0)
