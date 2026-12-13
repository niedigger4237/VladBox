package com.niefigger.hub.database

import com.niefigger.hub.GroupType
import java.util.UUID

internal enum class SelectionTransfer { COPY, MOVE }

/** A copy owns new counters and a separate definition. Moving changes only placement. */
internal fun transferSelection(
    profile: ProxyEntity, row: UserAutoSelectRow, target: ProxyGroup, order: Long,
    action: SelectionTransfer, copyName: String, allocate: (ProxyEntity) -> Long,
): Pair<ProxyEntity, UserAutoSelectRow> {
    require(profile.type == ProxyEntity.TYPE_USER_AUTO_SELECT && profile.id > 0 &&
        profile.id == row.logicalId && profile.uuid == row.uuid && row.revision in 1 until Long.MAX_VALUE)
    require(target.id > 0 && target.type == GroupType.BASIC && target.frontProxy <= 0 && target.landingProxy <= 0)
    require(target.id != row.sourceId && order > 0)
    val model = UserAutoSelect.decode(row.definition)
    require(model.members.none { it.uuid.toString() == profile.uuid })
    if (action == SelectionTransfer.MOVE) {
        require(target.id != profile.groupId)
        return profile.copy(groupId = target.id, userOrder = order) to row
    }
    val name = copyName.trim()
    require(name.length in 1..128 && name.none { it.isISOControl() })
    val duplicate = ProxyEntity(groupId = target.id, type = profile.type, userOrder = order,
        uuid = UUID.randomUUID().toString(), selectionName = name)
    duplicate.id = allocate(duplicate)
    require(duplicate.id > 0 && duplicate.id != profile.id)
    return duplicate to UserAutoSelectRow(uuid = duplicate.uuid, sourceId = row.sourceId,
        logicalId = duplicate.id, revision = 1, definition = model.encode())
}
