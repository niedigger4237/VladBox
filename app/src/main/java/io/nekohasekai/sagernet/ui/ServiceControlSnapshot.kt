package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.root.RootHealth

/** Read-only presentation snapshot, never a source of lifecycle commands. */
internal data class ServiceControlSnapshot(
    val state: BaseService.State,
    val health: RootHealth,
    val eventAt: Long,
) {
    companion object {
        val EMPTY = ServiceControlSnapshot(BaseService.State.Idle, RootHealth.UNKNOWN, 0L)

        fun decode(raw: LongArray): ServiceControlSnapshot? {
            if (raw.size != 3 || raw[2] <= 0L ||
                raw[0] !in 0L until BaseService.State.values().size.toLong() ||
                raw[1] !in 0L until RootHealth.values().size.toLong()) return null
            return ServiceControlSnapshot(BaseService.State.values()[raw[0].toInt()],
                RootHealth.values()[raw[1].toInt()], raw[2])
        }
    }
}
