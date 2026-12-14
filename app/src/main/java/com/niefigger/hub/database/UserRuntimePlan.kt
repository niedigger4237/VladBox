package com.niefigger.hub.database

import com.niefigger.hub.GroupType
import com.niefigger.hub.fmt.internal.AutoSelectSettings
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import java.security.MessageDigest
import org.json.JSONObject

/** Detached managed beans and a private revision, never the persistence row's numeric ID. */
internal class UserRuntimePlan(
    val native: AutoSelectValidator.Plan,
    val digest: String,
    val sourceId: Long,
    val dependencies: Set<Long>,
) {
    companion object {
        fun resolve(
            profile: ProxyEntity, owner: UserAutoSelectRow, destination: ProxyGroup,
            source: ProxyGroup, rows: List<ProxyEntity>,
        ): UserRuntimePlan = AutoSelectValidator.checked {
            require(profile.type == ProxyEntity.TYPE_USER_AUTO_SELECT && profile.id > 0 &&
                owner.logicalId == profile.id && owner.uuid == profile.uuid && owner.revision > 0)
            val key = requireNotNull(UserSelectionSnapshot.identity(profile.uuid))
            require(destination.id == profile.groupId && destination.type == GroupType.BASIC &&
                destination.frontProxy <= 0 && destination.landingProxy <= 0)
            require(owner.sourceId == source.id && source.id != destination.id)
            val model = UserAutoSelect.decode(owner.definition)
            require(model.members.none { it.uuid == key })
            val requested = model.members.mapTo(hashSetOf()) { it.uuid }
            // Revalidate every matching row, including duplicates, without hashing unrelated servers.
            val snapshot = UserSelectionSnapshot(source, rows.filter { UserSelectionSnapshot.identity(it.uuid) in requested })
            val state = snapshot.resolve(model)
            require(!state.empty)
            val byId = rows.associateBy { it.id }
            val eligible = snapshot.eligible().entries.associate { it.value to byId.getValue(it.key) }
            val ids = linkedSetOf<Long>()
            val members = model.members.filter { state.states[it.uuid] == UserMemberState.PRESENT }.map {
                val physical = eligible.getValue(it.uuid)
                require(physical.id != profile.id && ids.add(physical.id))
                AutoSelectValidator.Member(it.uuid.toString(), physical.requireBean().clone(),
                    publicServerOnly = it.choice == UserChoice.AUTOMATIC)
            }
            require(members.isNotEmpty())
            val policy = model.policy
            val load = AutoSelectSettings.load(JSONObject().put("type", policy.strategy.name)
                .put("settings", JSONObject(policy.loadSettings)))
            val observer = if (policy.monitor == UserMonitor.NONE) null else
                AutoSelectSettings.observer(policy.monitor.name, JSONObject(policy.observerSettings),
                    members.mapTo(linkedSetOf()) { it.tag })
            val fingerprint = MessageDigest.getInstance("SHA-256")
            // Definition covers strategy, observer, expected digests, choices and ordering.
            fingerprint.update(owner.definition)
            fingerprint.update("|$key|${profile.id}|${destination.id}|${source.id}|${owner.revision}|".toByteArray())
            for (member in members) {
                fingerprint.update("${member.tag}:${eligible.getValue(java.util.UUID.fromString(member.tag)).id}|".toByteArray())
            }
            UserRuntimePlan(AutoSelectValidator.Plan(members, com.niefigger.hub.fmt.internal.SelectionStrategy.valueOf(policy.strategy.name), load, observer),
                fingerprint.digest().joinToString("") { "%02x".format(it) }, source.id, ids)
        }
    }
}
