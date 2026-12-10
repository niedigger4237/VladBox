package com.niefigger.hub.data.group

import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.GroupType

/** Group selection and fallback policy; DAO and preference ownership stays with DataStore. */
internal object GroupSelectionPolicy {
    fun currentGroupId(
        readSelected: () -> Long,
        allGroups: () -> List<ProxyGroup>,
        createGroup: (ProxyGroup) -> Long,
        selectGroup: (Long) -> Unit,
    ): Long {
        val currentSelected = readSelected()
        if (currentSelected > 0L) return currentSelected
        val groups = allGroups()
        if (groups.isNotEmpty()) {
            val groupId = groups[0].id
            selectGroup(groupId)
            return groupId
        }
        val groupId = createGroup(ProxyGroup(ungrouped = true))
        selectGroup(groupId)
        return groupId
    }

    fun currentGroup(
        readSelected: () -> Long,
        getById: (Long) -> ProxyGroup?,
        allGroups: () -> List<ProxyGroup>,
        createGroup: (ProxyGroup) -> Long,
        selectGroup: (Long) -> Unit,
    ): ProxyGroup {
        var group: ProxyGroup? = null
        val currentSelected = readSelected()
        if (currentSelected > 0L) {
            group = getById(currentSelected)
        }
        if (group != null) return group
        val groups = allGroups()
        if (groups.isEmpty()) {
            group = ProxyGroup(ungrouped = true).apply {
                id = createGroup(this)
            }
        } else {
            group = groups[0]
        }
        selectGroup(group.id)
        return group
    }

    fun selectedGroupForImport(
        currentGroup: () -> ProxyGroup,
        allGroups: () -> List<ProxyGroup>,
    ): Long {
        val current = currentGroup()
        if (current.type == GroupType.BASIC) return current.id
        val groups = allGroups()
        return groups.find { it.type == GroupType.BASIC }!!.id
    }
}
