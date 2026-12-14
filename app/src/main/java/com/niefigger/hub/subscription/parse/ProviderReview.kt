package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.DefinitionProblem

/** Operation-local indices only. Neither these indices nor names are refresh identities. */
internal class ProviderReview {
    enum class State { READY, INCOMPATIBLE, DEPENDENCY, UNCHECKED }
    class Row(val document: Int, val name: String, val tag: String, val strategy: String,
              val members: Int, val state: State, val reason: DefinitionProblem?)
    private val entries = mutableListOf<Row>()
    private val accepted = mutableMapOf<Int, AutoSelectBean>()
    val rows: List<Row> get() = entries
    var documents = 0
    var physical = 0
    var blocked: DefinitionProblem? = null
    val compatible get() = accepted.size
    val incompatible get() = entries.count { it.state == State.INCOMPATIBLE || it.state == State.DEPENDENCY }
    val complete get() = blocked == null && entries.size == compatible

    fun add(row: Row, bean: AutoSelectBean?) {
        require((row.state == State.READY) == (bean != null))
        if (bean != null) accepted[entries.size] = bean
        entries.add(row)
    }

    fun select(parsed: List<AbstractBean>, indices: Set<Int>): List<AbstractBean> {
        require(blocked == null && indices.isNotEmpty() && accepted.keys.containsAll(indices))
        val chosen = java.util.IdentityHashMap<AbstractBean, Boolean>()
        indices.forEach { chosen[accepted.getValue(it)] = true }
        val result = parsed.filter { it !is AutoSelectBean || chosen.containsKey(it) }
        require(result.size == physical + indices.size)
        return result
    }
}

internal typealias ReviewDecision = suspend (ProviderReview) -> Set<Int>
