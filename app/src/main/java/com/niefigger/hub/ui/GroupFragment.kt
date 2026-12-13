package com.niefigger.hub.ui

import com.niefigger.hub.ui.profile.list.SubscriptionProjection

import com.niefigger.hub.ui.reorder.DragCommitQueue
import com.niefigger.hub.ui.reorder.DragOrderPolicy
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.view.*
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.GroupType
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.*
import com.niefigger.hub.databinding.LayoutGroupItemBinding
import com.niefigger.hub.fmt.toUniversalLink
import com.niefigger.hub.fmt.PortableChainBundle
import com.niefigger.hub.group.GroupUpdater
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.logging.readableMessage
import com.niefigger.hub.ui.feedback.showAllowingStateLoss
import com.niefigger.hub.ui.feedback.snackbar
import com.niefigger.hub.ui.documents.startFilesForResult
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.coroutines.onMainDispatcher
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.ui.layout.FixedLinearLayoutManager
import com.niefigger.hub.ui.layout.ListListener
import com.niefigger.hub.widget.QRCodeDialog
import com.niefigger.hub.ui.feedback.UndoSnackbarManager
import kotlinx.coroutines.delay
import com.niefigger.hub.util.Util
import com.niefigger.hub.util.toBytesString
import java.lang.NumberFormatException
import java.util.*

class GroupFragment : ToolbarFragment(R.layout.layout_group),
    Toolbar.OnMenuItemClickListener {

    lateinit var activity: MainActivity
    lateinit var groupListView: RecyclerView
    lateinit var layoutManager: LinearLayoutManager
    lateinit var groupAdapter: GroupAdapter
    lateinit var undoManager: UndoSnackbarManager<ProxyGroup>

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_group)
        toolbar.inflateMenu(R.menu.add_group_menu)
        toolbar.setOnMenuItemClickListener(this)
        if (!NieFiggerHub.isTv) {
            val oldBar = view.findViewById<View>(R.id.appbar)
            val parent = oldBar.parent as ViewGroup
            val index = parent.indexOfChild(oldBar)
            oldBar.visibility = View.GONE
            val host = androidx.compose.ui.platform.ComposeView(requireContext())
            parent.addView(host, index, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            com.niefigger.hub.ui.compose.installGroupHeader(this, host)
        }

        groupListView = view.findViewById(R.id.group_list)
        layoutManager = FixedLinearLayoutManager(groupListView)
        groupListView.layoutManager = layoutManager
        groupAdapter = GroupAdapter()
        GroupManager.addListener(groupAdapter)
        groupListView.adapter = groupAdapter

        undoManager = UndoSnackbarManager(activity, groupAdapter)

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
        ) {
            override fun getSwipeDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val index = viewHolder.bindingAdapterPosition
                groupAdapter.remove(index)
                undoManager.remove(index to (viewHolder as GroupHolder).proxyGroup)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                groupAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                groupAdapter.commitMove()
            }
        }).attachToRecyclerView(groupListView)

    }

    override fun onMenuItemClick(item: MenuItem): Boolean = onGroupAction(item.itemId)

    internal fun refreshSelectionSettings() {
        if (::groupAdapter.isInitialized && view != null) groupAdapter.notifyDataSetChanged()
    }

    fun onGroupAction(actionId: Int): Boolean {
        when (actionId) {
            R.id.action_selection_defaults -> {
                val options = SelectionDefaults.read()
                var choice = options.mode
                val clean = android.widget.CheckBox(requireContext()).apply {
                    setText(R.string.as_sub_remove)
                    isChecked = options.clean
                }
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.as_sub_mode)
                    .setSingleChoiceItems(resources.getStringArray(R.array.as_sub_modes).sliceArray(1..3),
                        choice - 1) { _, position -> choice = position + 1 }
                    .setView(clean).setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ -> SelectionDefaults(choice, clean.isChecked).save(); refreshSelectionSettings() }
                    .show()
            }
            R.id.action_new_group -> {
                startActivity(Intent(context, GroupSettingsActivity::class.java))
            }

            R.id.action_update_all -> {
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                    .setMessage(R.string.update_all_subscription)
                    .setPositiveButton(R.string.yes) { _, _ ->
                        HubDatabase.groupDao.allGroups()
                            .filter { it.type == GroupType.SUBSCRIPTION }
                            .forEach {
                                GroupUpdater.startUpdate(it, true)
                            }
                    }
                    .setNegativeButton(R.string.no, null)
                    .show()
            }
        }
        return true
    }

    private lateinit var selectedGroup: ProxyGroup

    private fun exportGroupProfiles(group: ProxyGroup): String {
        val profiles = HubDatabase.proxyDao.getByGroup(group.id)
        require(profiles.none { it.isAutoGroup() }) {
            getString(R.string.auto_select_group_export_unsupported)
        }
        require(group.frontProxy <= 0L && group.landingProxy <= 0L) {
            getString(R.string.portable_profile_group_proxies)
        }
        return PortableChainBundle.exportGroup(profiles) { ProfileManager.getProfile(it) }
    }

    private val exportProfiles =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { data ->
            if (data != null) {
                runOnDefaultDispatcher {
                    try {
                        val links = exportGroupProfiles(selectedGroup)
                        (requireActivity() as MainActivity).contentResolver.openOutputStream(
                            data
                        )!!.bufferedWriter().use {
                            it.write(links)
                        }
                        onMainDispatcher {
                            snackbar(getString(R.string.action_export_msg)).show()
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            snackbar(e.readableMessage).show()
                        }
                    }

                }
            }
        }

    inner class GroupAdapter : RecyclerView.Adapter<GroupHolder>(),
        GroupManager.Listener,
        UndoSnackbarManager.Interface<ProxyGroup> {

        val groupList = ArrayList<ProxyGroup>()

        suspend fun reload() {
            val groups = SubscriptionProjection.read().visible(HubDatabase.groupDao.allGroups()) {
                HubDatabase.proxyDao.countByGroup(it)
            }
            groupListView.post {
                groupList.clear()
                groupList.addAll(groups)
                notifyDataSetChanged()
            }
        }

        init {
            setHasStableIds(true)

            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupHolder {
            return GroupHolder(LayoutGroupItemBinding.inflate(layoutInflater, parent, false))
        }

        override fun onBindViewHolder(holder: GroupHolder, position: Int) {
            holder.bind(groupList[position])
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        private val updated = DragCommitQueue<ProfileGroupListPersistence.GroupOrderEdit>()

        fun move(from: Int, to: Int) {
            DragOrderPolicy.move(from, to,
                itemAt = { groupList[it] },
                placeAt = { index, item -> groupList[index] = item },
                readOrder = { it.userOrder },
                writeOrder = { item, order -> item.userOrder = order },
                markUpdated = { updated.stage(it.id, ProfileGroupListPersistence.GroupOrderEdit(it.id, it.userOrder)) },
            )
            notifyItemMoved(from, to)
        }

        fun commitMove() {
            if (!updated.submit()) return
            runOnDefaultDispatcher {
                try {
                    updated.drain { ProfileGroupListPersistence.saveGroupOrder(it) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.e(e)
                    onMainDispatcher {
                        if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())
                            .setMessage(e.message ?: getString(R.string.ui_order_save_failed))
                            .setPositiveButton(android.R.string.ok, null).show()
                    }
                }
            }
        }

        fun remove(index: Int) {
            groupList.removeAt(index)
            notifyItemRemoved(index)
        }

        override fun undo(actions: List<Pair<Int, ProxyGroup>>) {
            for ((index, item) in actions) {
                groupList.add(index, item)
                notifyItemInserted(index)
            }
        }

        override fun commit(actions: List<Pair<Int, ProxyGroup>>) {
            val groups = actions.map { it.second }
            runOnDefaultDispatcher {
                try {
                    GroupManager.deleteGroup(groups)
                } catch (e: Exception) {
                    onMainDispatcher {
                        if (isAdded) MaterialAlertDialogBuilder(requireContext())
                            .setMessage(e.message ?: getString(R.string.group_delete_failed))
                            .setPositiveButton(android.R.string.ok, null).show()
                    }
                } finally {
                    reload()
                }
            }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            delay(300L)

            onMainDispatcher {
                undoManager.flush()
                if (groupList.none { it.id == group.id }) {
                    groupList.add(group)
                    notifyItemInserted(groupList.size - 1)
                }

                if (group.type == GroupType.SUBSCRIPTION && (group.subscription?.lastUpdated ?: 0) == 0) {
                    GroupUpdater.startUpdate(group, true)
                }
            }
        }

        override suspend fun groupRemoved(groupId: Long) {
            val index = groupList.indexOfFirst { it.id == groupId }
            if (index == -1) return
            onMainDispatcher {
                undoManager.flush()
                if (HubDatabase.groupDao.allGroups().size <= 2 || groupList[index].type == GroupType.SUBSCRIPTION) {
                    runOnDefaultDispatcher {
                        reload()
                    }
                } else {
                    groupList.removeAt(index)
                    notifyItemRemoved(index)
                }
            }
        }

        override suspend fun groupUpdated(group: ProxyGroup) {
            val index = groupList.indexOfFirst { it.id == group.id }
            if (index == -1) {
                reload()
                return
            }
            groupList[index] = group
            onMainDispatcher {
                undoManager.flush()

                notifyItemChanged(index)
            }
        }

        override suspend fun groupUpdated(groupId: Long) {
            val index = groupList.indexOfFirst { it.id == groupId }
            if (index == -1) {
                reload()
                return
            }
            onMainDispatcher {
                notifyItemChanged(index)
            }
        }

    }

    override fun onDestroy() {
        if (::groupAdapter.isInitialized) {
            GroupManager.removeListener(groupAdapter)
        }

        super.onDestroy()

        if (!::undoManager.isInitialized) return
        undoManager.flush()
    }

    inner class GroupHolder(binding: LayoutGroupItemBinding) :
        RecyclerView.ViewHolder(binding.root),
        PopupMenu.OnMenuItemClickListener {

        lateinit var proxyGroup: ProxyGroup
        private val state = kotlinx.coroutines.flow.MutableStateFlow<com.niefigger.hub.ui.compose.GroupCardState?>(null)
        private val host = binding.root as androidx.compose.ui.platform.ComposeView

        init {
            com.niefigger.hub.ui.compose.installGroupCard(host, state,
                onEdit = {
                    startActivity(Intent(requireContext(), GroupSettingsActivity::class.java).apply {
                        putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, proxyGroup.id)
                    })
                },
                onUpdate = { GroupUpdater.startUpdate(proxyGroup, true) },
                onAction = { id -> selectedGroup = proxyGroup; onCardAction(id) }
            )
        }

        override fun onMenuItemClick(item: MenuItem): Boolean = onCardAction(item.itemId)

        private fun onCardAction(actionId: Int): Boolean {

            fun export(link: String) {
                val success = NieFiggerHub.trySetPrimaryClip(link)
                activity.snackbar(if (success) R.string.action_export_msg else R.string.action_export_err)
                    .show()
            }

            when (actionId) {
                R.id.action_general_selection -> {
                    val sourceId = proxyGroup.id
                    runOnDefaultDispatcher {
                        val result = try { UserAutoSelectStore.createGeneralNow(sourceId) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { ImportedSelection(ImportOutcome.FAILED) }
                        result.profile?.let { profile ->
                            NieFiggerHub.notifySelectorChanged(listOf(profile.groupId), listOf(profile.id))
                            ProfileManager.iterator { onAdd(profile) }
                            GroupManager.postReload(sourceId)
                        }
                        onMainDispatcher {
                            if (isAdded) snackbar(getString(when (result.outcome) {
                                ImportOutcome.CREATED -> R.string.asi_created
                                ImportOutcome.EXISTS -> R.string.asi_exists
                                ImportOutcome.EMPTY -> R.string.as_sub_kept
                                ImportOutcome.LIMIT -> R.string.asi_limit
                                else -> R.string.asi_failed
                            })).show()
                        }
                    }
                }
                R.id.action_new_auto_select -> {
                    startActivity(Intent(requireContext(), com.niefigger.hub.ui.profile.AutoSelectDetailsActivity::class.java)
                        .putExtra("selectionEditor", true).putExtra("selectionSource", proxyGroup.id))
                }

                R.id.action_universal_qr -> {
                    QRCodeDialog(
                        proxyGroup.toUniversalLink(), proxyGroup.displayName()
                    ).showAllowingStateLoss(parentFragmentManager)
                }

                R.id.action_universal_clipboard -> {
                    export(proxyGroup.toUniversalLink())
                }

                R.id.action_export_clipboard -> {
                    runOnDefaultDispatcher {
                        try {
                            val links = exportGroupProfiles(proxyGroup)
                            onMainDispatcher {
                                val success = NieFiggerHub.trySetPrimaryClip(links)
                                snackbar(getString(if (success) R.string.copy_toast_msg else R.string.action_export_err)).show()
                            }
                        } catch (e: Exception) {
                            onMainDispatcher { snackbar(e.readableMessage).show() }
                        }
                    }
                }

                R.id.action_export_file -> {
                    startFilesForResult(exportProfiles, "profiles_${proxyGroup.displayName()}.txt")
                }

                R.id.action_clear -> {
                    MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                        .setMessage(R.string.clear_profiles_message)
                        .setPositiveButton(R.string.yes) { _, _ ->
                            runOnDefaultDispatcher {
                                try {
                                    GroupManager.clearGroup(proxyGroup.id)
                                } catch (e: Exception) {
                                    onMainDispatcher {
                                        if (isAdded) MaterialAlertDialogBuilder(requireContext())
                                            .setMessage(e.message ?: getString(R.string.group_clear_failed))
                                            .setPositiveButton(android.R.string.ok, null).show()
                                    }
                                }
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }

            return true
        }


        fun bind(group: ProxyGroup) {
            proxyGroup = group

            val updating = group.id in GroupUpdater.updating
            val progress = GroupUpdater.progress[group.id]?.let {
                if (it.max > 0) (it.progress.toFloat() / it.max).coerceIn(0f, 1f) else null
            }
            var traffic = ""
            val subscription = proxyGroup.subscription
            if (subscription != null && subscription.bytesUsed > 0L) { // SIP008 & Open Online Config
                traffic = if (subscription.bytesRemaining > 0L) {
                    app.getString(
                        R.string.subscription_traffic, Formatter.formatFileSize(
                            app, subscription.bytesUsed
                        ), Formatter.formatFileSize(
                            app, subscription.bytesRemaining
                        )
                    )
                } else {
                    app.getString(
                        R.string.subscription_used, Formatter.formatFileSize(
                            app, subscription.bytesUsed
                        )
                    )
                }
            } else if (subscription != null && !subscription.subscriptionUserinfo.isNullOrBlank()) { // Raw
                val usage = com.niefigger.hub.subscription.http.SubscriptionUsage.parse(subscription.subscriptionUserinfo,
                    allowLocalRecommendation = true)
                val locale = androidx.core.os.ConfigurationCompat.getLocales(resources.configuration)[0]
                    ?: java.util.Locale.getDefault()
                val lines = mutableListOf<String>()
                if (usage.hasTraffic) {
                    lines.add(if (usage.total != null && usage.total > 0) {
                        getString(R.string.subscription_traffic, usage.used.toBytesString(locale),
                            usage.remaining.toBytesString(locale))
                    } else {
                        getString(R.string.subscription_used, usage.used.toBytesString(locale))
                    })
                }
                usage.expiresAt?.takeIf { it > 0 }?.let {
                    lines.add(getString(R.string.subscription_expire, Util.timeStamp2Text(it * 1000L)))
                }
                usage.recommendedHours?.let {
                    lines.add(resources.getQuantityString(R.plurals.subscription_recommended_hours, it, it))
                }
                traffic = lines.joinToString("\n")
            }

            state.value = com.niefigger.hub.ui.compose.GroupCardState(
                group.id, group.displayName(), subscription?.username ?: "", traffic, "",
                group.type == GroupType.SUBSCRIPTION, !group.ungrouped && !updating, updating, progress
            )

            runOnDefaultDispatcher {
                val size = SubscriptionProjection.read().count(group.id, HubDatabase.proxyDao.countByGroup(group.id))
                val policy = subscription?.let { SelectionDefaults.read().effective(it) }
                onMainDispatcher {
                    if (proxyGroup.id != group.id) return@onMainDispatcher
                    @Suppress("DEPRECATION")
                    val status = when (group.type) {
                        GroupType.BASIC -> if (size == 0L) getString(R.string.group_status_empty)
                            else getString(R.string.group_status_proxies, size)
                        GroupType.SUBSCRIPTION -> if (size == 0L) getString(R.string.group_status_empty_subscription)
                            else {
                                val date = Date((group.subscription?.lastUpdated ?: 0) * 1000L)
                                getString(R.string.group_status_proxies_subscription, size, "${date.month + 1} - ${date.date}")
                            }
                        else -> ""
                    }
                    state.value = state.value?.copy(status = if (policy == null) status
                        else status + "\n" + app.selectionStatus(policy))
                }

            }

        }
    }

}
