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
) {
    companion object {
        fun from(entity: ProxyEntity): AutoSelectDetailsModel {
            require(entity.type == ProxyEntity.TYPE_AUTO_SELECT)
            val plan = AutoSelectValidator.validate(requireNotNull(entity.autoSelectBean))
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
                protocols = plan.members.map { ProxyEntity().putBean(it.proxy).displayType() },
            )
        }
    }
}
