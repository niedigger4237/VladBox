package com.niefigger.hub.database

import com.niefigger.hub.bg.root.RootBootInputs
import com.niefigger.hub.fmt.AbstractBean
import java.util.concurrent.Callable

internal class ProfileEditConflict : IllegalStateException("Profile changed. Reopen the editor.")

/** Apply a bean edit to the current row without restoring old traffic, test or order metadata. */
internal object ProfileEditorPersistence {
    class Baseline(profile: ProxyEntity) {
        val id = profile.id
        val groupId = profile.groupId
        val type = profile.type
        private val bean = profile.requireBean().clone()

        fun matches(current: ProxyEntity): Boolean =
            current.id == id && current.groupId == groupId && current.type == type &&
                current.requireBean().name == bean.name && current.requireBean() == bean
    }

    data class Edit(val previous: ProxyEntity, val updated: ProxyEntity)

    fun save(baseline: Baseline, editedBean: AbstractBean): Edit =
        RootBootInputs.fenceTransaction {
            HubDatabase.instance.runInTransaction(Callable {
                saveWithinTransaction(baseline, editedBean,
                    read = { HubDatabase.proxyDao.getById(it) },
                    write = { HubDatabase.proxyDao.updateProxy(it) },
                )
            })
        }

    /** The caller owns the transaction and boot lease. */
    internal fun saveWithinTransaction(
        baseline: Baseline, editedBean: AbstractBean,
        read: (Long) -> ProxyEntity?, write: (ProxyEntity) -> Int,
    ): Edit {
        val latest = read(baseline.id) ?: throw ProfileEditConflict()
        if (!baseline.matches(latest)) throw ProfileEditConflict()
        val updated = latest.copy().putBean(editedBean)
        if (updated.type != baseline.type) throw ProfileEditConflict()
        if (write(updated) != 1) throw ProfileEditConflict()
        return Edit(latest, updated)
    }
}
