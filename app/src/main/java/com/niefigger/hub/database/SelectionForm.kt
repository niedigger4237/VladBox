package com.niefigger.hub.database

import java.util.UUID

internal enum class SelectionBlock { LOOPBACK, DUPLICATE, INCOMPATIBLE }
internal class SelectionLine(val id: Long, val label: String, val protocol: String,
    val candidate: SelectionCandidate?, val block: SelectionBlock?, val key: UUID?)
internal class SelectionForm(
    val id: Long, val owner: UUID?, val name: String, val destination: Long?,
    val sources: List<SelectionSource>, val destinations: List<SelectionSource>,
    val details: SelectionDetails?, val source: Long?, val lines: List<SelectionLine>,
)
internal class SelectionConflict : IllegalStateException()

/** Stage the whole edit against one snapshot. An intermediate control choice may be
 * removed only if the final policy has an explicit, usable replacement or disables it. */
internal fun UserSelectionSnapshot.commitChoices(
    previous: UserAutoSelect, edits: List<SelectionEdit>, policy: UserPolicy,
): UserAutoSelect {
    val members = previous.members.associateByTo(linkedMapOf()) { it.uuid }
    val fresh = choices().associateBy { it.uuid }
    val states = resolve(previous).states
    val changed = hashSetOf<UUID>()
    for (edit in edits) {
        if (edit is SelectionEdit.Exclude) {
            require(changed.add(edit.uuid))
            members[edit.uuid] = members.getValue(edit.uuid).copy(choice = UserChoice.EXCLUDED)
            continue
        }
        val receipt = when (edit) {
            is SelectionEdit.Include -> edit.candidate
            is SelectionEdit.Confirm -> edit.candidate
            is SelectionEdit.Replace -> edit.candidate
            else -> error("Unsupported member edit")
        }
        val key = receipt.uuid
        if (fresh[key]?.matches(receipt) != true) throw SelectionConflict()
        require(changed.add(key))
        var choice = UserChoice.MANUAL
        when (edit) {
            is SelectionEdit.Include -> require(key !in states || states[key] == UserMemberState.EXCLUDED)
            is SelectionEdit.Confirm -> require(states[key] == UserMemberState.CHANGED)
            is SelectionEdit.Replace -> {
                require(key !in states && changed.add(edit.original))
                val old = members.getValue(edit.original)
                require(states[old.uuid] in setOf(UserMemberState.MISSING, UserMemberState.AMBIGUOUS,
                    UserMemberState.UNSUPPORTED, UserMemberState.CHANGED) ||
                    old.choice == UserChoice.EXCLUDED && old.uuid !in fresh)
                if (old.choice == UserChoice.EXCLUDED) choice = UserChoice.EXCLUDED
                members.remove(edit.original)
            }
            else -> error("Unsupported member edit")
        }
        members[key] = UserMember(key, receipt.digest, choice)
    }
    val next = UserAutoSelect(policy, members.values.toList())
    val state = resolve(next)
    require(!state.missingControl && (previous.members.isNotEmpty() || !state.empty))
    return next
}

private val sensitiveLabel = Regex("""(?i)(?:[a-z][a-z0-9+.-]*://\S+|[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}|[a-z0-9_+/=-]{32,}|(?:password|token|key|uuid)\s*[:=]\s*\S+)""")
internal fun safeSelectionLabel(value: String) =
    sensitiveLabel.replace(value.take(512).filterNot { it.isISOControl() }, "…").take(160)

internal fun UserSelectionSnapshot.verifySelected(details: SelectionDetails?, lines: List<SelectionLine>) {
    val selected = details?.members?.filterValues { it == UserMemberState.PRESENT }?.keys.orEmpty()
    if (selected.isEmpty()) return
    val before = lines.mapNotNull { it.candidate }.associateBy { it.uuid }
    val now = choices().associateBy { it.uuid }
    if (selected.any { key -> now[key]?.let { before[key]?.matches(it) } != true }) throw SelectionConflict()
}
