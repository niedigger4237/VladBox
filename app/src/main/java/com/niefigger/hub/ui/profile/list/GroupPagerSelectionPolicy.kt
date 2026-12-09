package com.niefigger.hub.ui.profile.list

import com.niefigger.hub.database.ProxyGroup

/** Pager-specific group visibility and selection; view callbacks remain with the adapter. */
internal object GroupPagerSelectionPolicy {
    fun loadGroups(
        allGroups: () -> List<ProxyGroup>,
        createGroup: (ProxyGroup) -> Unit,
        countByGroup: (Long) -> Long,
    ): ArrayList<ProxyGroup> {
        var groups = ArrayList(allGroups())
        if (groups.isEmpty()) {
            createGroup(ProxyGroup(ungrouped = true))
            groups = ArrayList(allGroups())
        }
        groups.find { it.ungrouped }?.let {
            if (countByGroup(it.id) == 0L) {
                groups.remove(it)
            }
        }
        return groups
    }

    /** Return whether the pager should set its current item, preserving the old-list fallback. */
    fun selectPage(
        groups: List<ProxyGroup>,
        readSelected: () -> Long,
        previousGroups: () -> List<ProxyGroup>,
        readStoredSelection: () -> Long,
        writeStoredSelection: (Long) -> Unit,
        updateIndex: (Int) -> Unit,
    ): Boolean {
        var selectedGroup = readSelected()
        if (selectedGroup > 0L) {
            updateIndex(groups.indexOfFirst { it.id == selectedGroup })
            return true
        } else if (previousGroups().size == 1) {
            selectedGroup = previousGroups()[0].id
            if (readStoredSelection() != selectedGroup) {
                writeStoredSelection(selectedGroup)
            }
        }
        return false
    }
}
