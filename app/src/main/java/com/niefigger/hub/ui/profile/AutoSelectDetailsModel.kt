package com.niefigger.hub.ui.profile

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.internal.ProviderDefinition

/** Read-only projection. No raw definition, endpoint, tag, credential or probe URL. */
internal data class AutoSelectDetailsModel(
    val strategy: String,
    val observer: String,
    val interval: String?,
    val timeout: String?,
    val sampling: Int?,
    val protocols: List<String>,
    val weights: List<Int>?,
    internal val liveIdentity: AutoSelectLiveIdentity,
) {
    companion object {
        fun from(entity: ProxyEntity): AutoSelectDetailsModel {
            require(entity.isAutoGroup())
            val user = if (entity.type == ProxyEntity.TYPE_USER_AUTO_SELECT)
                com.niefigger.hub.database.UserAutoSelectStore.runtime(entity) else null
            val plan = user?.native ?: ProviderDefinition.read(entity).plan
            val settings = plan.monitor
            val observer = when (settings.kind.name) {
                "observatory" -> "Observatory"
                "burstObservatory" -> "Burst Observatory"
                else -> ""
            }
            return AutoSelectDetailsModel(
                strategy = plan.strategy,
                weights = plan.weights?.entries?.map { it.weight },
                observer = observer,
                interval = settings.interval,
                timeout = settings.timeout,
                sampling = settings.sampling,
                protocols = plan.members.map {
                    val protocol = ProxyEntity().putBean(it.proxy).displayType() +
                        if (it.capabilities.transport == "xhttp") " · XHTTP" else ""
                    if (user == null) protocol else listOf(
                        com.niefigger.hub.database.safeSelectionLabel(it.proxy.name.orEmpty()), protocol
                    ).filter { label -> label.isNotBlank() }.joinToString(" · ")
                },
                liveIdentity = AutoSelectLiveIdentity(entity.id,
                    user?.digest ?: com.niefigger.hub.fmt.internal.AutoSelectIdentity.digest(requireNotNull(entity.autoSelectBean)),
                    plan.members.map { it.tag }, plan.strategy, if (observer.isEmpty()) "none" else settings.kind.name),
            )
        }
    }
}
