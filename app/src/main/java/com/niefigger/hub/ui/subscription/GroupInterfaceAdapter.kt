package com.niefigger.hub.ui.subscription

import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.R
import com.niefigger.hub.database.GroupManager
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.ui.ThemedActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

class GroupInterfaceAdapter(context: ThemedActivity) : GroupManager.Interface {
    private val activity = WeakReference(context)
    private val publication = GroupUiPublication()
    private val dialogs = linkedSetOf<AlertDialog>()

    fun resume() { publication.resume() }

    fun pause() {
        publication.pause()
        val previous = dialogs.toList()
        dialogs.clear()
        previous.forEach { it.dismiss() }
    }

    fun close() {
        pause()
        activity.clear()
    }

    private fun current(epoch: GroupUiPublication.Epoch): ThemedActivity? =
        activity.get()?.takeIf {
            publication.accepts(epoch) && GroupManager.userInterface === this &&
                !it.isFinishing && !it.isDestroyed
        }

    private fun show(dialog: AlertDialog, onDismiss: () -> Unit = {}) {
        dialogs.add(dialog)
        dialog.setOnDismissListener {
            dialogs.remove(dialog)
            onDismiss()
        }
        try {
            dialog.show()
        } catch (e: Exception) {
            dialogs.remove(dialog)
            throw e
        }
    }

    private suspend fun awaitDialog(
        epoch: GroupUiPublication.Epoch,
        build: (ThemedActivity, CompletableDeferred<Boolean>) -> AlertDialog,
    ): Boolean {
        val context = current(epoch) ?: return false
        val answer = CompletableDeferred<Boolean>()
        val dialog = build(context, answer)
        try {
            show(dialog) { answer.complete(false) }
            return answer.await() && current(epoch) != null
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                dialogs.remove(dialog)
                dialog.dismiss()
            }
        }
    }

    override suspend fun confirm(message: String): Boolean = withContext(Dispatchers.Main.immediate) {
        val epoch = publication.capture() ?: return@withContext false
        awaitDialog(epoch) { context, answer ->
            MaterialAlertDialogBuilder(context).setTitle(R.string.confirm)
                .setMessage(message)
                .setPositiveButton(R.string.yes) { _, _ -> answer.complete(true) }
                .setNegativeButton(R.string.no) { _, _ -> answer.complete(false) }
                .create()
        }
    }

    override suspend fun onUpdateSuccess(
        group: ProxyGroup,
        changed: Int,
        added: List<String>,
        updated: Map<String, String>,
        deleted: List<String>,
        duplicate: List<String>,
        byUser: Boolean,
        loopbackCount: Int,
        selectionNotice: String?
    ) = withContext(Dispatchers.Main.immediate) {
        val epoch = publication.capture() ?: return@withContext
        val changes = publishUpdateSummary(epoch, group, changed, added, updated, deleted, duplicate, byUser)
        val warning = selectionNotice ?: if (loopbackCount > 0 && (byUser || changes != null))
            current(epoch)?.getString(R.string.subscription_loopback_warning, loopbackCount) else null
        if (changes == null && warning == null) return@withContext
        val status = listOfNotNull(warning, changes).joinToString("\n\n")
        delay(1000L)
        val context = current(epoch) ?: return@withContext
        show(MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.group_diff, group.displayName()))
            .setMessage(status.trim()).setPositiveButton(android.R.string.ok, null).create())
    }

    private fun publishUpdateSummary(
        epoch: GroupUiPublication.Epoch,
        group: ProxyGroup,
        changed: Int,
        added: List<String>,
        updated: Map<String, String>,
        deleted: List<String>,
        duplicate: List<String>,
        byUser: Boolean,
    ): String? {
        val context = current(epoch) ?: return null
        if (changed == 0 && duplicate.isEmpty()) {
            if (byUser) context.snackbar(context.getString(R.string.group_no_difference, group.displayName())).show()
            return null
        }

        context.snackbar(context.getString(R.string.group_updated, group.name, changed)).show()
        var status = ""
        if (added.isNotEmpty()) {
            status += context.getString(R.string.group_added, added.joinToString("\n", postfix = "\n\n"))
        }
        if (updated.isNotEmpty()) {
            status += context.getString(R.string.group_changed,
                updated.map { it }.joinToString("\n", postfix = "\n\n") {
                    if (it.key == it.value) it.key else "${it.key} => ${it.value}"
                })
        }
        if (deleted.isNotEmpty()) {
            status += context.getString(R.string.group_deleted, deleted.joinToString("\n", postfix = "\n\n"))
        }
        if (duplicate.isNotEmpty()) {
            status += context.getString(R.string.group_duplicate, duplicate.joinToString("\n", postfix = "\n\n"))
        }
        return status
    }

    override suspend fun onUpdateFailure(group: ProxyGroup, message: String) = withContext(Dispatchers.Main.immediate) {
        publication.capture()?.let { current(it)?.snackbar(message)?.show() }
        Unit
    }

    override suspend fun alert(message: String) = withContext(Dispatchers.Main.immediate) {
        val epoch = publication.capture() ?: return@withContext
        awaitDialog(epoch) { context, answer ->
            MaterialAlertDialogBuilder(context).setTitle(R.string.ooc_warning)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok) { _, _ -> answer.complete(true) }
                .create()
        }
        Unit
    }
}
