package com.niefigger.hub.ui

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ArrayAdapter
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import android.text.TextWatcher
import android.text.Editable
import androidx.activity.result.component1
import androidx.activity.result.component2
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.LayoutRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceFragmentCompat
import com.github.shadowsocks.plugin.Empty
import com.github.shadowsocks.plugin.fragment.AlertDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.Key
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.database.RuleEntity
import com.niefigger.hub.database.RouteProfiles
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.database.preference.OnPreferenceDataStoreChangeListener
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.coroutines.onMainDispatcher
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.util.android.PackageCache
import com.niefigger.hub.widget.AppListPreference
import com.niefigger.hub.ui.layout.ListListener
import com.niefigger.hub.widget.OutboundPreference
import kotlinx.parcelize.Parcelize
import com.niefigger.hub.ui.EditConfigPreference
import com.niefigger.hub.ui.assets.OnlineSrsPicker

@Suppress("UNCHECKED_CAST")
class RouteSettingsActivity(
    @LayoutRes resId: Int = R.layout.layout_settings_activity,
) : ThemedActivity(resId),
    OnPreferenceDataStoreChangeListener {

    fun init(packageName: String?) {
        RuleEntity().apply {
            if (!packageName.isNullOrBlank()) {
                packages = setOf(packageName)
                name = getString(R.string.route_for, PackageCache.loadLabel(packageName))
            }
        }.init()
    }

    fun RuleEntity.init() {
        DataStore.routeName = name
        DataStore.serverConfig = config
        DataStore.routeDomain = domains
        DataStore.routeIP = ip
        DataStore.routePort = port
        DataStore.routeSourcePort = sourcePort
        DataStore.routeNetwork = network
        DataStore.routeSource = source
        DataStore.routeProtocol = protocol
        DataStore.routeOutboundRule = outbound
        DataStore.routeOutbound = when (outbound) {
            0L -> 0
            -1L -> 1
            -2L -> 2
            else -> 3
        }
        DataStore.routePackages = packages.joinToString("\n")
    }

    fun RuleEntity.serialize() {
        name = DataStore.routeName
        config = DataStore.serverConfig
        domains = DataStore.routeDomain
        ip = DataStore.routeIP
        port = DataStore.routePort
        sourcePort = DataStore.routeSourcePort
        network = DataStore.routeNetwork
        source = DataStore.routeSource
        protocol = DataStore.routeProtocol
        outbound = when (DataStore.routeOutbound) {
            0 -> 0L
            1 -> -1L
            2 -> -2L
            else -> DataStore.routeOutboundRule
        }
        packages = DataStore.routePackages.split("\n").filter { it.isNotBlank() }.toSet()

        if (DataStore.editingId == 0L) {
            enabled = true
        }
    }

    private lateinit var editConfigPreference: EditConfigPreference

    fun needSave(): Boolean {
        return DataStore.dirty
    }

    fun PreferenceFragmentCompat.createPreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        addPreferencesFromResource(R.xml.route_preferences)

        editConfigPreference = findPreference(Key.SERVER_CONFIG)!!
    }

    override fun onResume() {
        super.onResume()

        if (::editConfigPreference.isInitialized) {
            editConfigPreference.notifyChanged()
        }
    }

    val selectProfileForAdd = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { (resultCode, data) ->
        if (resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profile = ProfileManager.getProfile(
                data!!.getLongExtra(
                    ProfileSelectActivity.EXTRA_PROFILE_ID, 0
                )
            ) ?: return@runOnDefaultDispatcher
            DataStore.routeOutboundRule = profile.id
            onMainDispatcher {
                if (nativeEditor) { DataStore.routeOutbound = 3; refreshEditor() } else outbound.value = "3"
            }
        }
    }

    val selectAppList = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { (_, _) ->
        if (nativeEditor) refreshEditor() else apps.postUpdate()
    }

    lateinit var outbound: OutboundPreference
    lateinit var apps: AppListPreference


    @Volatile private var onlineSrsInstalling = false

    private fun installOnlineSrs(item: OnlineSrsPicker.Item) {
        if (onlineSrsInstalling) return
        onlineSrsInstalling = true
        val expectedId = DataStore.editingId
        val expectedProfile = editorProfileId
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    com.niefigger.hub.fmt.SrsDownloads.installCatalog(item.name, item.downloadUrl, item.provider)
                }
                if (isFinishing || isDestroyed || DataStore.editingId != expectedId || editorProfileId != expectedProfile) return@launch
                val selector = item.name.removeSuffix(".srs").let {
                    if (it.startsWith("geoip-")) "geoip:" + it.removePrefix("geoip-")
                    else "geosite:" + it.removePrefix("geosite-")
                }
                if (selector.startsWith("geoip:")) {
                    val values = DataStore.routeIP.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                    if (selector !in values) values.add(selector)
                    DataStore.routeIP = values.joinToString("\n")
                } else {
                    val values = DataStore.routeDomain.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                    if (selector !in values) values.add(selector)
                    DataStore.routeDomain = values.joinToString("\n")
                }
                DataStore.dirty = true
                refreshEditor()
                Toast.makeText(this@RouteSettingsActivity, getString(R.string.srs_installed_selected, selector), Toast.LENGTH_LONG).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setTitle(getString(R.string.srs_download_failed)).setMessage(e.message ?: getString(R.string.ui_unknown_error))
                    .setPositiveButton(android.R.string.ok, null).show()
            } finally {
                onlineSrsInstalling = false
            }
        }
    }

    private fun showOnlineSrsPicker() {
        if (onlineSrsInstalling) return
        OnlineSrsPicker.show(this, onSelect = ::installOnlineSrs)
    }

    fun PreferenceFragmentCompat.viewCreated(view: View, savedInstanceState: Bundle?) {
        outbound = findPreference(Key.ROUTE_OUTBOUND)!!
        apps = findPreference(Key.ROUTE_PACKAGES)!!
        findPreference<Preference>("routeSrsPicker")?.setOnPreferenceClickListener { showInstalledSrs(); true }


        outbound.setOnPreferenceChangeListener { _, newValue ->
            if (newValue.toString() == "3") {
                selectProfileForAdd.launch(
                    Intent(
                        this@RouteSettingsActivity, ProfileSelectActivity::class.java
                    )
                )
                false
            } else {
                true
            }
        }

        apps.setOnPreferenceClickListener {
            selectAppList.launch(
                Intent(
                    this@RouteSettingsActivity, AppListActivity::class.java
                )
            )
            true
        }
    }

    private var editorProfileId: String? = null
    private var originalRule: RuleEntity? = null

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("route_editor_profile", editorProfileId)
        outState.putParcelable("route_editor_original", originalRule)
        super.onSaveInstanceState(outState)
    }

    val editorRevision = kotlinx.coroutines.flow.MutableStateFlow(0)
    private val nativeEditor get() = !NieFiggerHub.isTv
    fun refreshEditor() { editorRevision.value++ }
    fun editorSave() { runOnDefaultDispatcher { saveAndExit() } }
    fun editorDelete() {
        if (DataStore.editingId == 0L) finish()
        else DeleteConfirmationDialogFragment().apply {
            arg(ProfileIdArg(DataStore.editingId))
            key()
        }.show(supportFragmentManager, null)
    }
    private fun showNativeEditor() {
        val host = androidx.compose.ui.platform.ComposeView(this)
        setContentView(host)
        com.niefigger.hub.ui.compose.installRouteEditor(this, host)
    }
    fun showInstalledSrs() {
            val files = NieFiggerHub.application.externalAssets.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".srs") &&
                    (it.name.startsWith("geosite-") || it.name.startsWith("geoip-")) }
                ?.sortedBy { it.name }.orEmpty()
            if (files.isEmpty()) {
                MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setTitle(getString(R.string.srs_installed_empty))
                    .setMessage(getString(R.string.srs_install_first))
                    .setPositiveButton(getString(R.string.srs_open_assets)) { _, _ ->
                        startActivity(Intent(this@RouteSettingsActivity, AssetsActivity::class.java))
                    }.setNeutralButton("Online") { _, _ -> showOnlineSrsPicker() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            } else {
                val selectors = files.map { file ->
                    val base = file.name.removeSuffix(".srs")
                    if (base.startsWith("geoip-")) "geoip:" + base.removePrefix("geoip-")
                    else "geosite:" + base.removePrefix("geosite-")
                }
                val domains = DataStore.routeDomain.split('\n', ',').map { it.trim() }
                    .filter { it.isNotEmpty() }.toMutableList()
                val ips = DataStore.routeIP.split('\n', ',').map { it.trim() }
                    .filter { it.isNotEmpty() }.toMutableList()
                val selected = selectors.map { it in domains || it in ips }.toBooleanArray()
                val container = LinearLayout(this@RouteSettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    val pad = (16 * resources.displayMetrics.density).toInt()
                    setPadding(pad, pad, pad, 0)
                }
                val search = EditText(this@RouteSettingsActivity).apply {
                    hint = getString(R.string.editor_search_srs)
                    setSingleLine(true)
                }
                container.addView(search)
                val list = ListView(this@RouteSettingsActivity).apply {
                    choiceMode = ListView.CHOICE_MODE_MULTIPLE
                }
                container.addView(list, LinearLayout.LayoutParams(-1, (300 * resources.displayMetrics.density).toInt()))
                var visible = selectors.indices.toList()
                fun refresh(query: String) {
                    visible = selectors.indices.filter { selectors[it].contains(query, ignoreCase = true) }
                    list.adapter = ArrayAdapter(this@RouteSettingsActivity,
                        android.R.layout.simple_list_item_multiple_choice, visible.map { selectors[it] })
                    visible.forEachIndexed { position, index -> list.setItemChecked(position, selected[index]) }
                }
                refresh("")
                list.setOnItemClickListener { _, _, position, _ ->
                    selected[visible[position]] = list.isItemChecked(position)
                }
                search.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        refresh(s?.toString().orEmpty())
                    }
                    override fun afterTextChanged(s: Editable?) {}
                })
                MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setTitle(getString(R.string.srs_installed_rule_sets))
                    .setView(container)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        selectors.forEachIndexed { index, selector ->
                            val target = if (selector.startsWith("geoip:")) ips else domains
                            target.removeAll { it == selector }
                            if (selected[index]) target.add(selector)
                        }
                        DataStore.routeDomain = domains.joinToString("\n")
                        DataStore.routeIP = ips.joinToString("\n")
                        DataStore.dirty = true
                    }
                    .setNeutralButton("Online") { _, _ -> showOnlineSrsPicker() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }

    }
    fun displayPreferenceDialog(preference: Preference): Boolean {
        return false
    }

    class UnsavedChangesDialogFragment : AlertDialogFragment<Empty, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.unsaved_changes_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                runOnDefaultDispatcher {
                    (requireActivity() as RouteSettingsActivity).saveAndExit()
                }
            }
            setNegativeButton(R.string.no) { _, _ ->
                requireActivity().finish()
            }
            setNeutralButton(android.R.string.cancel, null)
        }
    }

    @Parcelize
    data class ProfileIdArg(val ruleId: Long) : Parcelable
    class DeleteConfirmationDialogFragment : AlertDialogFragment<ProfileIdArg, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.delete_route_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                (requireActivity() as RouteSettingsActivity).deleteEditedRule(arg.ruleId)
            }
            setNegativeButton(R.string.no, null)
        }
    }

    private fun deleteEditedRule(id: Long) {
        runOnDefaultDispatcher {
            try {
                val profile = requireNotNull(editorProfileId) { getString(R.string.routing_profile_reopen_rules) }
                val original = requireNotNull(originalRule) { getString(R.string.routing_profile_reopen_rules) }
                check(id == original.id) { "Rule editor changed" }
                ProfileManager.deleteRule(id, profile, original)
                onMainDispatcher { finish() }
            } catch (e: Exception) {
                onMainDispatcher {
                    if (!isFinishing) MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                        .setMessage(e.message ?: getString(R.string.routing_delete_failed))
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            }
        }
    }

    companion object {
        const val EXTRA_ROUTE_ID = "id"
        const val EXTRA_PACKAGE_NAME = "pkg"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installBackGuard({ needSave() }) {
            UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
        }
        if (!nativeEditor) setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.cag_route)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        editorProfileId = savedInstanceState?.getString("route_editor_profile")
        @Suppress("DEPRECATION")
        originalRule = savedInstanceState?.getParcelable<RuleEntity>("route_editor_original")
        if (savedInstanceState == null) {
            val editingId = intent.getLongExtra(EXTRA_ROUTE_ID, 0L)
            DataStore.editingId = editingId
            runOnDefaultDispatcher {
                val active = RouteProfiles.activeInputs()
                editorProfileId = active.id
                if (editingId == 0L) {
                    init(intent.getStringExtra(EXTRA_PACKAGE_NAME))
                } else {
                    val ruleEntity = active.rules.firstOrNull { it.id == editingId }
                    if (ruleEntity == null) {
                        onMainDispatcher {
                            finish()
                        }
                        return@runOnDefaultDispatcher
                    }
                    originalRule = ruleEntity.copy(packages = ruleEntity.packages.toSet())
                    ruleEntity.init()
                }

                onMainDispatcher {
                    if (nativeEditor) showNativeEditor() else supportFragmentManager.beginTransaction()
                        .replace(R.id.settings, MyPreferenceFragmentCompat())
                        .commit()

                    DataStore.dirty = false
                    DataStore.profileCacheStore.registerChangeListener(this@RouteSettingsActivity)
                }
            }
        } else if (nativeEditor) {
            showNativeEditor()
            DataStore.profileCacheStore.registerChangeListener(this)
        }
    }

    private fun missingRouteSrs(tags: List<String>): List<String> {
        val assets = NieFiggerHub.application.externalAssets
        return tags.map { it.replaceFirst(':', '-') + ".srs" }.filter { filename ->
            val file = File(assets, filename)
            !file.isFile || file.length() == 0L
        }
    }

    suspend fun saveAndExit(skipSrsWarning: Boolean = false) {
        if (onlineSrsInstalling) {
            onMainDispatcher {
                if (!isFinishing && !isDestroyed) Toast.makeText(this@RouteSettingsActivity,
                    getString(R.string.srs_download_running), Toast.LENGTH_SHORT).show()
            }
            return
        }

        if (!needSave()) {
            onMainDispatcher {
                MaterialAlertDialogBuilder(this@RouteSettingsActivity).setTitle(R.string.empty_route)
                    .setMessage(R.string.empty_route_notice)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            return
        }

        val conditions = runCatching {
            com.niefigger.hub.config.routing.RouteConditionValidation.parse(
                DataStore.routeDomain, DataStore.routeIP, DataStore.routeSource,
                DataStore.routePort, DataStore.routeSourcePort)
        }
        if (conditions.isFailure) {
            onMainDispatcher {
                MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setMessage(conditions.exceptionOrNull()?.message ?: "Invalid routing condition")
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            return
        }

        val outbound = when (DataStore.routeOutbound) {
            0 -> 0L
            1 -> -1L
            2 -> -2L
            else -> DataStore.routeOutboundRule
        }
        val outboundValidation = runCatching {
            require(DataStore.routeOutbound in 0..3) { "Invalid routing action" }
            require(DataStore.routeOutbound != 3 || outbound > 0L) { "Choose a proxy profile" }
            com.niefigger.hub.fmt.RouteOutboundPolicy.validateId(outbound) { id ->
                HubDatabase.proxyDao.getById(id) != null
            }
        }
        if (outboundValidation.isFailure) {
            onMainDispatcher {
                MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setMessage(outboundValidation.exceptionOrNull()?.message ?: "Invalid routing outbound")
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            return
        }
        if (DataStore.routeNetwork == "icmp" && outbound !in setOf(-1L, -2L)) {
            onMainDispatcher {
                MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setMessage(getString(R.string.routing_icmp_actions))
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            return
        }

        val dnsChoice = com.niefigger.hub.fmt.RouteDnsChoice
        val targetValidation = runCatching { dnsChoice.validatedTarget(DataStore.serverConfig) }
        if (targetValidation.isFailure) {
            onMainDispatcher {
                MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setMessage(getString(R.string.routing_dns_target_invalid))
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            return
        }
        val selectedDns = targetValidation.getOrThrow()
        if (selectedDns.isNotEmpty() &&
            (dnsChoice.choices.none { it.first == selectedDns } ||
                !dnsChoice.eligible(DataStore.serverConfig, DataStore.routeDomain,
                    DataStore.routePackages.lines().filter { it.isNotBlank() },
                    DataStore.routeIP, DataStore.routePort, DataStore.routeSourcePort,
                    DataStore.routeNetwork, DataStore.routeSource, DataStore.routeProtocol))) {
            onMainDispatcher {
                MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setMessage(getString(R.string.routing_dns_automatic_conditions))
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            return
        }

        val logical = com.niefigger.hub.fmt.LogicalRulePolicy
        val validation = runCatching {
            val mode = logical.validatedMode(DataStore.serverConfig)
            if (mode.isNotEmpty()) {
                require(listOf(DataStore.routeDomain, DataStore.routeIP, DataStore.routePort,
                    DataStore.routeSourcePort, DataStore.routeNetwork, DataStore.routeSource,
                    DataStore.routeProtocol, DataStore.routePackages).any { it.isNotBlank() } ||
                    com.niefigger.hub.fmt.RouteAdvancedConditions.hasConditions(DataStore.serverConfig)) {
                    "Logical rule requires at least one condition"
                }
            }
        }
        if (validation.isFailure) {
            onMainDispatcher {
                MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setMessage(when (val detail = validation.exceptionOrNull()?.message) {
                        "Logical rule requires at least one condition" -> getString(R.string.routing_logical_condition_required)
                        "Invalid logical match mode", null -> getString(R.string.routing_invalid_logical_rule)
                        else -> detail
                    })
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            return
        }

        val localTags = runCatching {
            com.niefigger.hub.fmt.RouteCustomPolicy.editorLocalRuleSets(
                conditions.getOrThrow(), DataStore.serverConfig)
        }
        if (localTags.isFailure) {
            onMainDispatcher {
                MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setMessage(localTags.exceptionOrNull()?.message ?: getString(R.string.routing_invalid_custom_rule))
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            return
        }

        if (!skipSrsWarning) {
            val missing = missingRouteSrs(localTags.getOrThrow())
            if (missing.isNotEmpty()) {
                onMainDispatcher {
                    MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                        .setTitle(getString(R.string.srs_missing_rule_sets))
                        .setMessage(getString(R.string.srs_missing_not_installed) + "\n\n" +
                            missing.joinToString("\n") +
                            "\n\n" + getString(R.string.routing_srs_install_or_save))
                        .setPositiveButton(getString(R.string.srs_open_assets)) { _, _ ->
                            startActivity(Intent(this@RouteSettingsActivity, AssetsActivity::class.java))
                        }
                        .setNeutralButton(getString(R.string.routing_save_anyway)) { _, _ ->
                            runOnDefaultDispatcher { saveAndExit(skipSrsWarning = true) }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                return
            }
        }

        try {
            val profile = requireNotNull(editorProfileId) { getString(R.string.routing_profile_reopen_rules) }
            val editingId = DataStore.editingId
            if (editingId == 0L) {
                check(originalRule == null) { "Rule editor changed" }
                ProfileManager.createRule(RuleEntity().apply { serialize() }, expectedProfile = profile)
                if (intent.hasExtra(EXTRA_PACKAGE_NAME)) setResult(RESULT_OK, Intent())
            } else {
                val original = requireNotNull(originalRule) { getString(R.string.routing_profile_reopen_rules) }
                check(original.id == editingId) { "Rule editor changed. Reopen rules." }
                ProfileManager.updateRule(original.copy().apply { serialize() }, profile, original)
            }
            onMainDispatcher { finish() }
        } catch (e: Exception) {
            onMainDispatcher {
                if (!isFinishing) MaterialAlertDialogBuilder(this@RouteSettingsActivity)
                    .setMessage(e.message ?: getString(R.string.routing_save_failed))
                    .setPositiveButton(android.R.string.ok, null).show()
            }
        }

    }

    val child by lazy { supportFragmentManager.findFragmentById(R.id.settings) as MyPreferenceFragmentCompat }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (nativeEditor) return false
        menuInflater.inflate(R.menu.profile_config_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem) =
        if (item.itemId == android.R.id.home) onSupportNavigateUp() else child.onOptionsItemSelected(item)


    override fun onSupportNavigateUp(): Boolean = super.onSupportNavigateUp()

    override fun onDestroy() {
        DataStore.profileCacheStore.unregisterChangeListener(this)
        super.onDestroy()
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        if (key != Key.PROFILE_DIRTY) {
            DataStore.dirty = true
        }
    }

    class MyPreferenceFragmentCompat : PreferenceFragmentCompat() {

        var activity: RouteSettingsActivity? = null

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.preferenceDataStore = DataStore.profileCacheStore
            try {
                activity = (requireActivity() as RouteSettingsActivity).apply {
                    createPreferences(savedInstanceState, rootKey)
                }
            } catch (e: Exception) {
                Toast.makeText(
                    NieFiggerHub.application,
                    R.string.profile_preferences_load_failed,
                    Toast.LENGTH_SHORT
                ).show()
                Logs.e(e)
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)

            ViewCompat.setOnApplyWindowInsetsListener(listView, ListListener)

            activity?.apply {
                viewCreated(view, savedInstanceState)
            }
        }

        override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
            R.id.action_delete -> {
                if (DataStore.editingId == 0L) {
                    requireActivity().finish()
                } else {
                    DeleteConfirmationDialogFragment().apply {
                        arg(ProfileIdArg(DataStore.editingId))
                        key()
                    }.show(parentFragmentManager, null)
                }
                true
            }

            R.id.action_apply -> {
                runOnDefaultDispatcher {
                    activity?.saveAndExit()
                }
                true
            }

            else -> false
        }

        override fun onDisplayPreferenceDialog(preference: Preference) {
            activity?.apply {
                if (displayPreferenceDialog(preference)) return
            }
            super.onDisplayPreferenceDialog(preference)
        }

    }

    object PasswordSummaryProvider : Preference.SummaryProvider<EditTextPreference> {

        override fun provideSummary(preference: EditTextPreference): CharSequence {
            val text = preference.text
            return if (text.isNullOrBlank()) {
                preference.context.getString(androidx.preference.R.string.not_set)
            } else {
                "\u2022".repeat(text.length)
            }
        }

    }

}
