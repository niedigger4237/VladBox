package com.niefigger.hub.database

import java.util.UUID
import org.json.JSONObject

internal data class SelectionSource(val id: Long, val name: String)
internal enum class SelectionIssue { SOURCE_REMOVED, SOURCE_INCOMPATIBLE, CONTROL_MISSING, NO_MEMBERS }

/** The receipt is scoped to one physical row. Never log connection fingerprints. */
internal class SelectionCandidate(
    val id: Long, val uuid: UUID, internal val digest: String, val automatic: Boolean,
) {
    fun matches(other: SelectionCandidate) = id == other.id && uuid == other.uuid && digest == other.digest
}

internal class SelectionDetails(
    val revision: Long, val source: Long?, val policy: UserPolicy,
    val members: Map<UUID, UserMemberState>, val candidates: List<SelectionCandidate>,
    val issue: SelectionIssue?,
)

internal sealed interface SelectionEdit {
    class Include(val candidate: SelectionCandidate) : SelectionEdit
    class Exclude(val uuid: UUID) : SelectionEdit
    class Confirm(val candidate: SelectionCandidate) : SelectionEdit
    class Replace(val original: UUID, val candidate: SelectionCandidate) : SelectionEdit
    class IncludeNew(val enabled: Boolean) : SelectionEdit
}

/** Validate the candidate seen by the editor against the write transaction, even if
 * the owner revision did not change when the subscription rotated credentials. */
internal fun UserSelectionSnapshot.applyEdit(model: UserAutoSelect, edit: SelectionEdit): UserAutoSelect {
    val states = resolve(model).states
    val members = model.members.toMutableList()
    var policy = model.policy
    fun checked(candidate: SelectionCandidate): UserMember {
        require(choices().any { it.matches(candidate) })
        return UserMember(candidate.uuid, candidate.digest, UserChoice.MANUAL)
    }
    fun index(key: UUID) = members.indexOfFirst { it.uuid == key }.also { require(it >= 0) }
    when (edit) {
        is SelectionEdit.IncludeNew -> policy = policy.copy(includeNew = edit.enabled)
        is SelectionEdit.Exclude -> {
            val i = index(edit.uuid)
            members[i] = members[i].copy(choice = UserChoice.EXCLUDED)
        }
        is SelectionEdit.Include -> {
            val member = checked(edit.candidate)
            if (member.uuid !in states) members.add(member)
            else {
                require(states[member.uuid] == UserMemberState.EXCLUDED)
                members[index(member.uuid)] = member
            }
        }
        is SelectionEdit.Confirm -> {
            val member = checked(edit.candidate)
            require(states[member.uuid] == UserMemberState.CHANGED)
            members[index(member.uuid)] = member
        }
        is SelectionEdit.Replace -> {
            val i = index(edit.original)
            val old = members[i]
            val target = checked(edit.candidate)
            require(target.uuid !in states)
            require(states[old.uuid] in setOf(UserMemberState.MISSING, UserMemberState.AMBIGUOUS) ||
                old.choice == UserChoice.EXCLUDED && old.uuid !in eligible().values)
            members[i] = if (old.choice == UserChoice.EXCLUDED) target.copy(choice = old.choice) else target
            if (model.validate() == old.uuid.toString()) {
                val settings = JSONObject(policy.observerSettings)
                settings.getJSONObject("pingConfig").put("connectivityOutbound", target.uuid.toString())
                policy = policy.copy(observerSettings = settings.toString())
            }
        }
    }
    return UserAutoSelect(policy, members).also { it.validate() }
}
