package com.niefigger.hub.ui.profile

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.internal.AutoSelectValidator

/** Read-only projection. No raw definition, endpoint, tag, credential or probe URL. */
internal data class AutoSelectDetailsModel(
    val strategy: String,
    val observer: String,
    val interval: String?,
    val timeout: String?,
    val sampling: Int?,
    val protocols: List<String>,
    internal val liveIdentity: AutoSelectLiveIdentity,
) {
    companion object {
        fun from(entity: ProxyEntity): AutoSelectDetailsModel {
            require(entity.isAutoGroup())
            val user = if (entity.type == ProxyEntity.TYPE_USER_AUTO_SELECT)
                com.niefigger.hub.database.UserAutoSelectStore.runtime(entity) else null
            val plan = user?.native ?: AutoSelectValidator.validate(requireNotNull(entity.autoSelectBean))
            val settings = plan.observer
            val observer = when (settings?.get("type")) {
                "observatory" -> "Observatory"
                "burstObservatory" -> "Burst Observatory"
                else -> ""
            }
            return AutoSelectDetailsModel(
                strategy = plan.strategy,
                observer = observer,
                interval = settings?.get("interval") as? String,
                timeout = settings?.get("timeout") as? String,
                sampling = settings?.get("sampling") as? Int,
                protocols = plan.members.map {
                    val protocol = ProxyEntity().putBean(it.proxy).displayType()
                    if (user == null) protocol else listOf(
                        com.niefigger.hub.database.safeSelectionLabel(it.proxy.name.orEmpty()), protocol
                    ).filter { label -> label.isNotBlank() }.joinToString(" · ")
                },
                liveIdentity = AutoSelectLiveIdentity(entity.id,
                    user?.digest ?: com.niefigger.hub.fmt.internal.AutoSelectIdentity.digest(requireNotNull(entity.autoSelectBean)),
                    plan.members.map { it.tag }, plan.strategy, settings?.get("type") as? String ?: "none"),
            )
        }
    }
}
