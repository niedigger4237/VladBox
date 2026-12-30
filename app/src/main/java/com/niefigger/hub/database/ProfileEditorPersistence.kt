package com.niefigger.hub.database

import com.niefigger.hub.config.wireguard.proton.HandshakeIssue
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import com.niefigger.hub.GroupType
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

    /** Move only the fresh row; unsaved editor changes are not part of a move. */
    fun move(profileId: Long, sourceGroupId: Long, targetGroupId: Long): Edit =
        RouteProfiles.withDependencyFence {
            RootBootInputs.fenceTransaction {
                HubDatabase.instance.runInTransaction(Callable {
                    moveWithinTransaction(profileId, sourceGroupId, targetGroupId,
                        read = { HubDatabase.proxyDao.getById(it) },
                        readGroup = { HubDatabase.groupDao.getById(it) },
                        write = { HubDatabase.proxyDao.updateProxy(it) },
                    )
                })
            }
        }

    internal fun moveWithinTransaction(
        profileId: Long, sourceGroupId: Long, targetGroupId: Long,
        read: (Long) -> ProxyEntity?, readGroup: (Long) -> ProxyGroup?,
        write: (ProxyEntity) -> Int,
    ): Edit {
        val latest = read(profileId) ?: throw ProfileEditConflict()
        if (latest.isAutoGroup() || latest.id != profileId || latest.groupId != sourceGroupId ||
            sourceGroupId == targetGroupId) throw ProfileEditConflict()
        if (readGroup(sourceGroupId)?.type != GroupType.BASIC ||
            readGroup(targetGroupId)?.type != GroupType.BASIC) throw ProfileEditConflict()
        if (AutoSelectTopologyPolicy.handshake(latest.requireBean()))
            AutoSelectTopologyPolicy.requireStandalone(readGroup(targetGroupId))
        val updated = latest.copy(groupId = targetGroupId)
        if (write(updated) != 1) throw ProfileEditConflict()
        return Edit(latest, updated)
    }

    /** The caller owns the transaction and boot lease. */
    internal fun saveWithinTransaction(
        baseline: Baseline, editedBean: AbstractBean,
        read: (Long) -> ProxyEntity?, write: (ProxyEntity) -> Int,
        readGroup: (Long) -> ProxyGroup? = { HubDatabase.groupDao.getById(it) },
    ): Edit {
        val latest = read(baseline.id) ?: throw ProfileEditConflict()
        if (!baseline.matches(latest) || latest.isAutoGroup()) throw ProfileEditConflict()
        val hd = AutoSelectTopologyPolicy.handshake(editedBean)
        // An in-place type switch could silently change a session or turn an existing hop into HD.
        if (hd != AutoSelectTopologyPolicy.handshake(latest.requireBean())) throw HandshakeIssue(Code.HD_STRUCTURE)
        com.niefigger.hub.fmt.internal.AutoSelectAdmission.checkStored(editedBean,
            if (hd) readGroup(latest.groupId) else null)
        AutoSelectTopologyPolicy.requireChain(editedBean, read)
        val updated = latest.copy().putBean(editedBean)
        if (updated.type != baseline.type) throw ProfileEditConflict()
        if (write(updated) != 1) throw ProfileEditConflict()
        return Edit(latest, updated)
    }
}
