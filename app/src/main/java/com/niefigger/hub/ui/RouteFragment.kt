package com.niefigger.hub.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.android.material.color.MaterialColors
import androidx.activity.OnBackPressedCallback
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import androidx.annotation.StringRes
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.database.RouteProfiles
import com.niefigger.hub.database.RouteRuleReset
import com.niefigger.hub.database.RuleEntity
import com.niefigger.hub.data.route.RuleOrderPolicy
import com.niefigger.hub.data.route.RoutingRulePersistence
import com.niefigger.hub.databinding.LayoutEmptyRouteBinding
import com.niefigger.hub.databinding.LayoutRouteItemBinding
import com.niefigger.hub.fmt.RouteDnsChoice
import com.niefigger.hub.ui.dns.dnsTargetLabel
import com.niefigger.hub.util.coroutines.onMainDispatcher
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.ui.layout.FixedLinearLayoutManager
import com.niefigger.hub.ui.layout.ListListener
import com.niefigger.hub.ui.feedback.UndoSnackbarManager

class RouteFragment : ToolbarFragment(R.layout.layout_route), Toolbar.OnMenuItemClickListener {

    private lateinit var routeBackCallback: OnBackPressedCallback
    private var showingRules = false
    private val barCanGoBack = androidx.compose.runtime.mutableStateOf(false)
    private val barTitle = androidx.compose.runtime.mutableStateOf("")
    private val barSubtitle = androidx.compose.runtime.mutableStateOf<String?>(null)

    private fun syncComposeBar() {
        barCanGoBack.value = showingRules
        toolbar.menu.findItem(R.id.action_new_route)?.isVisible = showingRules
        toolbar.setNavigationIcon(if (showingRules) R.drawable.baseline_arrow_back_24 else R.drawable.ic_navigation_menu)
        toolbar.setNavigationOnClickListener {
            if (showingRules) renderProfileHome() else activity.binding.drawerLayout.openDrawer(androidx.core.view.GravityCompat.START)
        }
        barTitle.value = toolbar.title?.toString().orEmpty()
        barSubtitle.value = toolbar.subtitle?.toString()
    }
    private lateinit var profileHome: LinearLayout
    lateinit var activity: MainActivity
    lateinit var ruleListView: RecyclerView
    lateinit var ruleAdapter: RuleAdapter
    lateinit var undoManager: UndoSnackbarManager<RuleEntity>

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        activity = requireActivity() as MainActivity
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner,
            object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() { renderProfileHome() }
            }.also { routeBackCallback = it })

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_route)
        toolbar.subtitle = getString(R.string.routing_logic_default)
        toolbar.inflateMenu(R.menu.add_route_menu)
        toolbar.setOnMenuItemClickListener(this)
        syncComposeBar()
        if (!com.niefigger.hub.NieFiggerHub.isTv) {
            val oldBar = view.findViewById<View>(R.id.appbar)
            val parent = oldBar.parent as ViewGroup
            val host = androidx.compose.ui.platform.ComposeView(requireContext())
            host.setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            oldBar.visibility = View.GONE
            parent.addView(host, parent.indexOfChild(oldBar), ViewGroup.LayoutParams(-1, -2))
            syncComposeBar()
            host.setContent {
                com.niefigger.hub.ui.compose.HubTheme {
                    com.niefigger.hub.ui.compose.HubTopAppBar(
                        title = barTitle.value,
                        subtitle = barSubtitle.value,
                        onNavigation = { activity.binding.drawerLayout.openDrawer(androidx.core.view.GravityCompat.START) },
                        onBack = if (barCanGoBack.value) ({ renderProfileHome() }) else null,
                        onReset = { handleRouteAction(R.id.action_reset_route) },
                        resetLabel = getString(R.string.route_reset)
                    )
                }
            }
        }

        val content = view.findViewById<LinearLayout>(R.id.route_content)
        profileHome = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), 0)
        }
        content.addView(ScrollView(requireContext()).apply { addView(profileHome) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        ruleListView = view.findViewById(R.id.route_list)
        ruleListView.layoutManager = FixedLinearLayoutManager(ruleListView)
        ruleAdapter = RuleAdapter()
        ProfileManager.addListener(ruleAdapter)
        ruleListView.adapter = ruleAdapter
        undoManager = UndoSnackbarManager(activity, ruleAdapter)

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START) {

            override fun getSwipeDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (viewHolder is RuleAdapter.DocumentHolder) {
                0
            } else {
                super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (viewHolder is RuleAdapter.DocumentHolder) {
                0
            } else {
                super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val index = viewHolder.bindingAdapterPosition
                if (index <= 0) return
                val rule = (viewHolder as RuleAdapter.RuleHolder).rule
                // Persist the swipe immediately; the snackbar only offers restoration.
                val deleted = ruleAdapter.deleteBoundRule(rule)
                if (deleted > 0) {
                    ruleAdapter.remove(index)
                    undoManager.remove(index to rule)
                    NieFiggerHub.notifyRoutingChanged()
                } else {
                    ruleAdapter.notifyItemChanged(index)
                }
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                return if (target is RuleAdapter.DocumentHolder) false
                else ruleAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                ruleAdapter.commitMove()
            }
        }).attachToRecyclerView(ruleListView)
    }

    override fun onResume() {
        super.onResume()
        if (showingRules) {
            toolbar.subtitle = RouteProfiles.all().firstOrNull { it.id == RouteProfiles.selectedId() }?.name ?: "Default"
            syncComposeBar()
            if (::ruleAdapter.isInitialized) runOnDefaultDispatcher { ruleAdapter.reload() }
        } else renderProfileHome()
    }


    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun openRules() {
        showingRules = true
        routeBackCallback.isEnabled = true
        (profileHome.parent as View).visibility = View.GONE
        ruleListView.visibility = View.VISIBLE
        toolbar.setTitle(R.string.menu_route)
        toolbar.subtitle = RouteProfiles.all().firstOrNull { it.id == RouteProfiles.selectedId() }?.name
        syncComposeBar()
        runOnDefaultDispatcher { ruleAdapter.reload() }
    }

    private fun profileAction(block: () -> Unit) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                renderProfileHome()
            } catch (e: Exception) {
                MaterialAlertDialogBuilder(requireContext())
                    .setMessage(e.message ?: getString(R.string.ui_operation_failed))
                    .setPositiveButton(android.R.string.ok, null).show()
            }
        }
    }

    private fun profileNameDialog(id: String? = null, duplicate: Boolean = false) {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.route_profile_name)
            setSingleLine()
            val original = RouteProfiles.all().firstOrNull { it.id == id }?.name.orEmpty()
            setText(if (duplicate) "$original copy" else original)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (duplicate) getString(R.string.routing_profile_duplicate) else if (id == null) getString(R.string.routing_profile_new) else getString(R.string.routing_profile_rename))
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) profileAction {
                    if (id == null) RouteProfiles.create(name)
                    else if (duplicate) RouteProfiles.duplicate(id, name)
                    else RouteProfiles.rename(id, name)
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun renderProfileHome() {
        if (!::profileHome.isInitialized) return
        showingRules = false
        routeBackCallback.isEnabled = false
        toolbar.subtitle = null
        toolbar.title = getString(R.string.routing_profiles_title)
        syncComposeBar()
        ruleListView.visibility = View.GONE
        (profileHome.parent as View).visibility = View.VISIBLE
        profileHome.removeAllViews()
        val snapshot = RouteProfiles.backupSnapshot()
        val tiles = snapshot.profiles.map { profile ->
            val active = profile.id == snapshot.selected
            com.niefigger.hub.ui.compose.RouteProfileTile(
                profile.id, profile.name, active,
                profile.routeFinal,
                profile.rules.size
            )
        }
        val host = androidx.compose.ui.platform.ComposeView(requireContext())
        profileHome.addView(host, LinearLayout.LayoutParams(-1, -2))
        com.niefigger.hub.ui.compose.installRouteProfiles(host, tiles,
            create = { profileNameDialog() },
            select = { id -> profileAction { RouteProfiles.select(id) } },
            edit = { openRules() },
            rename = { id -> profileNameDialog(id) },
            duplicate = { id -> profileNameDialog(id, duplicate = true) },
            delete = { id ->
                val profile = RouteProfiles.all().firstOrNull { it.id == id }
                if (profile != null) MaterialAlertDialogBuilder(requireContext())
                    .setTitle(getString(R.string.routing_delete_named, profile.name))
                    .setMessage(getString(R.string.routing_delete_profile_message))
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        profileAction { RouteProfiles.delete(id) }
                    }.setNegativeButton(android.R.string.cancel, null).show()
            })
    }

    override fun onDestroy() {
        if (::ruleAdapter.isInitialized) {
            ProfileManager.removeListener(ruleAdapter)
        }
        super.onDestroy()
    }

    override fun onMenuItemClick(item: MenuItem): Boolean = handleRouteAction(item.itemId)

    private fun handleRouteAction(itemId: Int): Boolean {
        when (itemId) {
            R.id.action_new_route -> {
                startActivity(Intent(context, RouteSettingsActivity::class.java))
            }
            R.id.action_reset_route -> {
                val expectedProfile = try {
                    if (showingRules) ruleAdapter.boundProfileId() else RouteProfiles.selectedId()
                } catch (e: Exception) {
                    MaterialAlertDialogBuilder(activity)
                        .setMessage(e.message ?: getString(R.string.routing_profile_read_failed))
                        .setPositiveButton(android.R.string.ok, null).show()
                    return true
                }
                if (expectedProfile == null) {
                    MaterialAlertDialogBuilder(activity)
                        .setMessage(getString(R.string.routing_profile_reopen_rules))
                        .setPositiveButton(android.R.string.ok, null).show()
                    return true
                }
                MaterialAlertDialogBuilder(activity).setTitle(R.string.confirm)
                    .setMessage(R.string.clear_profiles_message)
                    .setPositiveButton(R.string.yes) { _, _ ->
                        runOnDefaultDispatcher {
                            try {
                                RouteRuleReset.reset(expectedProfile)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onMainDispatcher {
                                    if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())
                                        .setMessage(e.message ?: getString(R.string.routing_reset_failed))
                                        .setPositiveButton(android.R.string.ok, null).show()
                                }
                            }
                            ruleAdapter.reload()
                        }
                    }
                    .setNegativeButton(R.string.no, null)
                    .show()
            }
        }
        return true
    }

    inner class RuleAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>(), ProfileManager.RuleListener, UndoSnackbarManager.Interface<RuleEntity> {

        val ruleList = ArrayList<RuleEntity>()
        private var loadedProfileId: String? = null
        private var dragStart: List<RuleOrderPolicy.Entry>? = null
        private var committing = false
        private val undoOwners = mutableMapOf<Long, String>()

        fun boundProfileId(): String? = loadedProfileId

        fun deleteBoundRule(rule: RuleEntity): Int {
            val profile = loadedProfileId ?: return 0
            return try {
                RoutingRulePersistence.deleteBound(profile, rule)
                    .also { if (it > 0) undoOwners[rule.id] = profile }
            } catch (e: Exception) {
                if (isAdded) MaterialAlertDialogBuilder(requireContext())
                    .setMessage(e.message ?: getString(R.string.routing_delete_failed))
                    .setPositiveButton(android.R.string.ok, null).show()
                0
            }
        }

        private fun editBound(profile: String?, block: () -> Unit) {
            if (profile == null) return
            runOnDefaultDispatcher {
                try {
                    RouteProfiles.editActive(profile, block)
                    NieFiggerHub.notifyRoutingChanged()
                } catch (e: Exception) {
                    onMainDispatcher {
                        if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())
                            .setMessage(e.message ?: getString(R.string.routing_edit_failed))
                            .setPositiveButton(android.R.string.ok, null).show()
                    }
                }
                reload()
            }
        }
        suspend fun reload() {
            val (profileId, rules) = RoutingRulePersistence.loadActiveRules()
            ruleListView.post {
                if (dragStart != null || committing) return@post
                loadedProfileId = profileId
                ruleList.clear()
                ruleList.addAll(rules)
                ruleAdapter.notifyDataSetChanged()
                if (!showingRules && isAdded && view != null) renderProfileHome()
            }
        }

        init {
            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ): RecyclerView.ViewHolder {
            return if (viewType == 0) {
                DocumentHolder(LayoutEmptyRouteBinding.inflate(layoutInflater, parent, false))
            } else {
                RuleHolder(LayoutRouteItemBinding.inflate(layoutInflater, parent, false))
            }
        }

        override fun getItemViewType(position: Int): Int {
            if (position == 0) return 0
            return 1
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is DocumentHolder) {
                holder.bind()
            } else if (holder is RuleHolder) {
                holder.bind(ruleList[position - 1])
            }
        }

        override fun getItemCount(): Int {
            return ruleList.size + 1
        }

        override fun getItemId(position: Int): Long {
            if (position == 0) return 0L
            return ruleList[position - 1].id
        }

        fun move(from: Int, to: Int): Boolean {
            if (committing || loadedProfileId == null ||
                from !in 1..ruleList.size || to !in 1..ruleList.size || from == to) return false
            if (dragStart == null) dragStart = ruleList.map { RuleOrderPolicy.Entry(it.id, it.userOrder) }
            ruleList.add(to - 1, ruleList.removeAt(from - 1))
            notifyItemMoved(from, to)
            return true
        }

        fun commitMove() {
            val expected = dragStart ?: return
            val profileId = loadedProfileId ?: return
            val desired = ruleList.map { it.id }
            dragStart = null
            if (expected.map { it.id } == desired) return
            committing = true
            runOnDefaultDispatcher {
                val result = runCatching { ProfileManager.reorderRules(profileId, expected, desired) }
                onMainDispatcher {
                    committing = false
                    if (isAdded && view != null) {
                        if (result.isSuccess) NieFiggerHub.notifyRoutingChanged()
                        else MaterialAlertDialogBuilder(requireContext())
                            .setMessage(result.exceptionOrNull()?.message ?: getString(R.string.routing_reorder_failed))
                            .setPositiveButton(android.R.string.ok, null).show()
                    }
                }
                reload()
            }
        }

        fun remove(index: Int) {
            ruleList.removeAt(index - 1)
            notifyItemRemoved(index)
        }

        override fun undo(actions: List<Pair<Int, RuleEntity>>) {
            val owner = loadedProfileId ?: return
            val owners = actions.map { undoOwners.remove(it.second.id) }
            if (owners.any { it != owner }) {
                if (isAdded) MaterialAlertDialogBuilder(requireContext())
                    .setMessage(getString(R.string.routing_profile_cannot_undo))
                    .setPositiveButton(android.R.string.ok, null).show()
                return
            }
            editBound(owner) {
                RoutingRulePersistence.restoreDeletedWithinFence(actions)
            }
        }

        // Deletion was already persisted in onSwiped.
        override fun commit(actions: List<Pair<Int, RuleEntity>>) {
            actions.forEach { undoOwners.remove(it.second.id) }
        }

        override suspend fun onAdd(rule: RuleEntity) { reload() }
        override suspend fun onUpdated(rule: RuleEntity) { reload() }
        override suspend fun onRemoved(ruleId: Long) { reload() }
        override suspend fun onCleared() { reload() }

        inner class DocumentHolder(val binding: LayoutEmptyRouteBinding) : RecyclerView.ViewHolder(binding.root) {
            private val host = androidx.compose.ui.platform.ComposeView(binding.root.context)
            init {
                val root = binding.root as ViewGroup
                root.removeAllViews()
                root.addView(host, ViewGroup.LayoutParams(-1, -2))
            }
            fun bind() {
                val ctx = binding.root.context
                val boundProfile = loadedProfileId
                // Both settings screens use the same persisted values and resource arrays.
                val dnsValues = ctx.resources.getStringArray(R.array.dns_routing_mode_values)
                val dnsNames = ctx.resources.getStringArray(R.array.dns_routing_mode_names)
                val dnsShortNames = ctx.resources.getStringArray(R.array.dns_routing_mode_short_names)
                // Match the generator's historical remote fallback for unknown values.
                val dnsIndex = dnsValues.indexOf(DataStore.dnsMain).takeIf { it >= 0 }
                    ?: dnsValues.indexOf("remote")
                com.niefigger.hub.ui.compose.installRouteSettingsTiles(host,
                    ctx.getString(if (DataStore.routeFinal == "direct") R.string.route_direct else R.string.route_proxy),
                    dnsShortNames[dnsIndex],
                    onOutbound = {
                    val values = arrayOf("proxy", "direct")
                    MaterialAlertDialogBuilder(activity).setTitle(R.string.route_outbound)
                        .setSingleChoiceItems(
                            arrayOf(getString(R.string.route_proxy), getString(R.string.route_direct)),
                            values.indexOf(DataStore.routeFinal).coerceAtLeast(0)
                        ) { d, which ->
                            d.dismiss()
                            editBound(boundProfile) { DataStore.routeFinal = values[which] }
                        }.setNegativeButton(R.string.no, null).show()
                },
                onDns = {
                    val selected = dnsValues.indexOf(DataStore.dnsMain).takeIf { it >= 0 }
                        ?: dnsValues.indexOf("remote")
                    MaterialAlertDialogBuilder(activity).setTitle(R.string.dns_routing_mode)
                        .setSingleChoiceItems(dnsNames, selected) { d, which ->
                            d.dismiss()
                            editBound(boundProfile) { DataStore.dnsMain = dnsValues[which] }
                        }.setNegativeButton(R.string.no, null).show()
                },
                onAssets = {
                    startActivity(Intent(requireContext(), AssetsActivity::class.java))
                }, onAddRule = { handleRouteAction(R.id.action_new_route); Unit },
                    onDnsRules = { startActivity(Intent(requireContext(), DnsRulesActivity::class.java)) })
            }
        }

        inner class RuleHolder(binding: LayoutRouteItemBinding) : RecyclerView.ViewHolder(binding.root) {

            lateinit var rule: RuleEntity
            private val host = binding.root as androidx.compose.ui.platform.ComposeView
            fun bind(ruleEntity: RuleEntity) {
                rule = ruleEntity
                val boundProfile = loadedProfileId
                host.setContent {
                    com.niefigger.hub.ui.compose.HubTheme {
                        val context = androidx.compose.ui.platform.LocalContext.current
                        com.niefigger.hub.ui.compose.RuleTile(ruleEntity.displayName(context), context.routeRuleSummary(ruleEntity),
                            ruleEntity.displayOutbound(context), ruleEntity.enabled,
                            toggle = { checked ->
                                editBound(boundProfile) {
                                    RoutingRulePersistence.setEnabledWithinFence(ruleEntity, checked)
                                }
                            },
                            edit = {
                                startActivity(Intent(requireContext(), RouteSettingsActivity::class.java).apply {
                                    putExtra(RouteSettingsActivity.EXTRA_ROUTE_ID, ruleEntity.id)
                                })
                            })
                    }
                }
            }
        }
    }
}

private fun Context.routeRuleSummary(rule: RuleEntity): String = with(rule) {
    val summary = buildString {
        fun field(@StringRes label: Int, value: String) {
            if (value.isNotBlank()) appendLine(getString(R.string.routing_summary_field, getString(label), value))
        }

        val target = runCatching { RouteDnsChoice.validatedTarget(config) }
        if (target.isFailure || target.getOrNull().orEmpty().isNotEmpty()) {
            val label = target.getOrNull()?.let { dnsTargetLabel(it) } ?: getString(R.string.routing_dns_target_invalid)
            appendLine(getString(R.string.routing_summary_dns, label))
        }
        if (runCatching { RouteDnsChoice.clean(config) }.getOrDefault(config).isNotBlank()) {
            appendLine(getString(R.string.editor_custom_configuration))
        }
        if (domains.isNotBlank()) appendLine(domains)
        if (ip.isNotBlank()) appendLine(ip)
        field(R.string.editor_source_ip_addresses, source)
        field(R.string.editor_source_ports, sourcePort)
        field(R.string.editor_destination_ports, port)
        field(R.string.editor_transport_protocol, network)
        field(R.string.editor_protocol, protocol)
        if (packages.isNotEmpty()) appendLine(resources.getQuantityString(R.plurals.apps_message, packages.size, packages.size))
    }.trim()
    val lines = summary.lineSequence().take(4).toList()
    if (lines.size > 3) lines.take(3).joinToString("\n", postfix = "\n...") else summary
}
