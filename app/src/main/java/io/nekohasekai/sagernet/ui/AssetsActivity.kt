package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.BackupAssets
import io.nekohasekai.sagernet.fmt.SrsSourcePolicy
import io.nekohasekai.sagernet.fmt.SrsMetadata
import io.nekohasekai.sagernet.fmt.SrsTransfer
import io.nekohasekai.sagernet.fmt.SrsCoreValidation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.provider.OpenableColumns
import android.text.format.DateFormat
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import io.nekohasekai.sagernet.ui.compose.HubTheme
import io.nekohasekai.sagernet.ui.compose.VladTopAppBar
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isInvisible
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.databinding.LayoutAssetItemBinding
import io.nekohasekai.sagernet.databinding.LayoutAssetsBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import libcore.Libcore
import java.io.File
import android.util.Log
import java.util.Date


/** Manages local sing-box binary Rule Sets. Only .srs files are accepted. */
class AssetsActivity : ThemedActivity() {

    lateinit var adapter: AssetAdapter
    lateinit var layout: LayoutAssetsBinding
    lateinit var undoManager: UndoSnackbarManager<File>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { finish() }
        })
        layout = LayoutAssetsBinding.inflate(layoutInflater)
        setContentView(layout.root)
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.route_assets)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }
        if (!SagerNet.isTv) {
            val oldBar = findViewById<View>(R.id.appbar)
            val barParent = oldBar.parent as LinearLayout
            val host = ComposeView(this)
            host.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            oldBar.visibility = View.GONE
            barParent.addView(host, barParent.indexOfChild(oldBar), LinearLayout.LayoutParams(-1, -2))
            host.setContent {
                HubTheme {
                    VladTopAppBar(
                        title = getString(R.string.route_assets),
                        onNavigation = { finish() },
                        onBack = { finish() },
                        extraActions = {
                            IconButton(onClick = { startFilesForResult(importFile, "*/*") }) {
                                Icon(painterResource(R.drawable.ic_action_note_add), getString(R.string.action_import_file))
                            }
                            var expanded by remember { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { expanded = true }) {
                                    Icon(painterResource(R.drawable.ic_baseline_more_vert_24), "More options")
                                }
                                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                    DropdownMenuItem(text = { Text(getString(R.string.route_rules_provider)) },
                                        onClick = { expanded = false; showProvider() })
                                    DropdownMenuItem(text = { Text("Download / replace SRS rule sets") },
                                        onClick = { expanded = false; downloadSelectedRuleSets() })
                                    DropdownMenuItem(text = { Text("Update all installed SRS") },
                                        onClick = { expanded = false; updateAllInstalledSrs() })
                                    DropdownMenuItem(text = { Text("Detect missing sources") },
                                        onClick = { expanded = false; detectSources() })
                                    DropdownMenuItem(text = { Text("Assign missing sources") },
                                        onClick = { expanded = false; chooseBulkSource() })
                                    DropdownMenuItem(text = { Text(getString(R.string.route_rules_custom)) },
                                        onClick = { expanded = false; editSources() })
                                }
                            }
                        }
                    )
                }
            }
        }
        val panel = androidx.compose.ui.platform.ComposeView(this)
        val parent = layout.refreshLayout.parent as LinearLayout
        parent.addView(panel, parent.indexOfChild(layout.refreshLayout), LinearLayout.LayoutParams(-1, -2))
        io.nekohasekai.sagernet.ui.compose.installAssetsPanel(panel, assetCount, assetBytes, assetLoading, assetQuery,
            update = { updateAllInstalledSrs() }, download = { downloadSelectedRuleSets() },
            sources = { editSources() }, provider = { showProvider() },
            importFile = { startFilesForResult(importFile, "*/*") },
            search = { assetQuery.value = it; adapter.applyFilter() })
        layout.recyclerView.layoutManager = FixedLinearLayoutManager(layout.recyclerView)
        adapter = AssetAdapter()
        layout.recyclerView.adapter = adapter
        layout.refreshLayout.setOnRefreshListener {
            loadInstalledSets()
        }
        layout.refreshLayout.setColorSchemeColors(getColorAttr(R.attr.primaryOrTextPrimary))
        undoManager = UndoSnackbarManager(this, adapter)
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.START) {
            override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) =
                super.getSwipeDirs(recyclerView, viewHolder)
            override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val index = viewHolder.bindingAdapterPosition
                if (index == RecyclerView.NO_POSITION || index !in adapter.assets.indices) return
                val file = adapter.assets[index]
                MaterialAlertDialogBuilder(this@AssetsActivity)
                    .setTitle("Delete SRS database?")
                    .setMessage("Delete ${file.name}? Rules referencing it may stop working.")
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        lifecycleScope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    io.nekohasekai.sagernet.database.BackupAssets.delete(file.name)
                                }
                                snackbar("SRS deleted. Reconnect an active VPN/ROOT session to apply changes.").show()
                            } catch (e: Exception) {
                                alert(e.readableMessage).tryToShow()
                            } finally {
                                adapter.reloadAssets()
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> adapter.notifyItemChanged(index) }
                    .setOnCancelListener { adapter.notifyItemChanged(index) }
                    .show()
            }
        }).attachToRecyclerView(layout.recyclerView)
        lifecycleScope.launch { runCatching { adapter.reloadAssets() }.onFailure { Log.e("VladBoxSRS", "Initial SRS listing failed", it); alert(it.readableMessage).tryToShow() } }
    }

    override fun snackbarInternal(text: CharSequence): Snackbar =
        Snackbar.make(layout.coordinator, text, Snackbar.LENGTH_LONG)

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.import_asset_menu, menu)
        return true
    }

    private val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val name = contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    .takeIf { it >= 0 }?.let(cursor::getString) else null
            }?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
            if (!io.nekohasekai.sagernet.database.BackupAssets.validName(name)) {
                alert(getString(R.string.route_not_asset, name)).show()
                return@registerForActivityResult
            }
            lifecycleScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val target = File(SagerNet.application.externalAssets, name)
                        val admission = BackupAssets.admission(name)
                        val temp = File.createTempFile("import-", ".tmp", target.parentFile)
                        try {
                            val operation = currentCoroutineContext()
                            runInterruptible {
                                val input = contentResolver.openInputStream(uri) ?: error("Cannot open selected file")
                                input.use { stream ->
                                    temp.outputStream().use { output ->
                                        SrsTransfer.copy(stream, output, checkActive = { operation.ensureActive() })
                                    }
                                }
                                SrsCoreValidation.requireValid(temp)
                            }
                            io.nekohasekai.sagernet.database.BackupAssets.withLock {
                                operation.ensureActive()
                                io.nekohasekai.sagernet.database.BackupAssets.install(temp, target.name, null, "Custom", admission.ticket)
                            }
                        } finally { temp.delete() }
                    }
                    adapter.reloadAssets()
                    snackbar("SRS import completed. Reconnect an active VPN/ROOT session if changed.").show()
                }.onFailure {
                    if (it is CancellationException) throw it
                    if (!isFinishing && !isDestroyed) alert(it.readableMessage).tryToShow()
                }
            }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_import_file -> startFilesForResult(importFile, "*/*")
            R.id.action_geo_custom -> editSources()
            R.id.action_download_rule_sets -> downloadSelectedRuleSets()
            R.id.action_update_all_srs -> updateAllInstalledSrs()
            R.id.action_geo_provider -> showProvider()
            R.id.action_srs_detect_sources -> detectSources()
            R.id.action_srs_assign_sources -> chooseBulkSource()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun showProvider() {
        if (loading) return
                val ids = resources.getStringArray(R.array.srs_provider_values).map(String::toInt)
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.route_rules_provider)
                    .setSingleChoiceItems(R.array.rules_dat_provider, ids.indexOf(DataStore.rulesProvider).coerceAtLeast(0)) { d, i ->
                        d.dismiss()
                        if (loading) return@setSingleChoiceItems
                        if (ids[i] == 4) editSources() else {
                            DataStore.rulesProvider = ids[i]
                            downloadSelectedRuleSets()
                        }
                    }.show()

    }
    private val assetCount = kotlinx.coroutines.flow.MutableStateFlow(0)
    private val assetBytes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private val assetLoading = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val assetQuery = kotlinx.coroutines.flow.MutableStateFlow("")
    private fun editSources() {
        if (loading) return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        fun field(label: String, value: String) = EditText(this).apply {
            hint = label
            setSingleLine()
            setText(value)
            box.addView(this)
        }
        val ip = field("GeoIP URL", DataStore.geoipSrsSource)
        val site = field("GeoSite URL", DataStore.geositeSrsSource)
        MaterialAlertDialogBuilder(this).setTitle(R.string.route_rules_custom)
            .setMessage(R.string.srs_source_hint).setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (loading) return@setPositiveButton
                DataStore.geoipSrsSource = ip.text.toString().trim()
                DataStore.geositeSrsSource = site.text.toString().trim()
                DataStore.rulesProvider = 4
                downloadSelectedRuleSets()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun downloadSelectedRuleSets() {
        if (loading) return
        val selectedProvider = DataStore.rulesProvider
        if (selectedProvider != 4) {
            loading = true
            assetLoading.value = true
            layout.refreshLayout.isRefreshing = true
            lifecycleScope.launch {
                try {
                    var updated = 0
                    var unchanged = 0
                    var skipped = 0
                    withContext(Dispatchers.IO) {
                        val provider = selectedProvider
                        val dir = SagerNet.application.externalAssets
                        val admissions = BackupAssets.withLock {
                            val files = if (provider == 5) SrsSourcePolicy.runetNames.map { File(dir, it) }
                                else requireNotNull(dir.listFiles()) { "Cannot list SRS files" }
                                    .filter { it.isFile && it.extension.equals("srs", true) }
                            files.map { it to runCatching { BackupAssets.admission(it.name) } }
                        }
                        val errors = mutableListOf<String>()
                        for ((file, captured) in admissions) {
                            try {
                                val admission = captured.getOrThrow()
                                val url = SrsSourcePolicy.providerUrl(provider, file.name)
                                if (url == null || !SrsSourcePolicy.mayDownload(admission.exists, admission.source, url)) {
                                    skipped++
                                    continue
                                }
                                if (downloadRuleSetFromUrl(file, url, SrsSourcePolicy.label(url), admission)) updated++ else unchanged++
                            } catch (e: Exception) { if (e is CancellationException) throw e; errors.add("${file.name}: ${e.message}") }
                        }
                        if (errors.isNotEmpty()) {
                            throw java.io.IOException("Failed to update ${errors.size} rule sets:\n" + errors.take(5).joinToString("\n") + reconnectHint(updated))
                        }
                    }
                    snackbar("Updated: $updated, unchanged: $unchanged, skipped: $skipped" + reconnectHint(updated)).show()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (!isFinishing && !isDestroyed) alert(e.readableMessage).tryToShow()
                } finally {
                    runCatching { adapter.reloadAssets() }
                    loading = false
                    assetLoading.value = false
                    layout.refreshLayout.isRefreshing = false
                }
            }
            return
        }
        val sources = listOf(
            "geoip-custom.srs" to DataStore.geoipSrsSource.trim(),
            "geosite-custom.srs" to DataStore.geositeSrsSource.trim()
        )
        if (sources.all { it.second.isBlank() }) {
            alert("Enter at least one GeoIP or GeoSite SRS URL first.").tryToShow()
            return
        }
        loading = true
        assetLoading.value = true
        layout.refreshLayout.isRefreshing = true
        lifecycleScope.launch {
            try {
                var updated = 0
                var unchanged = 0
                withContext(Dispatchers.IO) {
                    val admissions = BackupAssets.withLock {
                        sources.filter { it.second.isNotBlank() }.map { (name, source) ->
                            Triple(name, SrsSourcePolicy.resolve(source, name), BackupAssets.admission(name))
                        }
                    }
                    admissions.forEach { (name, source, admission) ->
                        if (downloadRuleSetFromUrl(File(SagerNet.application.externalAssets, name),
                                source, "Custom", admission)) updated++ else unchanged++
                    }
                }
                adapter.reloadAssets()
                snackbar("Updated: $updated, unchanged: $unchanged" + reconnectHint(updated)).show()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                adapter.reloadAssets()
                if (!isFinishing && !isDestroyed) alert(e.readableMessage).tryToShow()
            } finally {
                loading = false
        assetLoading.value = false
                layout.refreshLayout.isRefreshing = false
            }
        }
    }

    private fun runSourceOperation(work: suspend () -> String) {
        if (loading) return
        loading = true
        assetLoading.value = true
        layout.refreshLayout.isRefreshing = true
        lifecycleScope.launch {
            try {
                val message = withContext(Dispatchers.IO) { work() }
                snackbar(message).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) alert(e.readableMessage).tryToShow()
            } finally {
                try { adapter.reloadAssets() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { if (!isFinishing && !isDestroyed) alert(e.readableMessage).tryToShow() }
                finally {
                    loading = false
                    assetLoading.value = false
                    layout.refreshLayout.isRefreshing = false
                }
            }
        }
    }

    private fun chooseFileSource(file: File) {
        if (loading || file in updating) return
        lifecycleScope.launch {
            try {
                val target = withContext(Dispatchers.IO) { BackupAssets.sourceTarget(file.name) }
                if (loading || isFinishing || isDestroyed) return@launch
                val choices = mutableListOf<Pair<String, String?>>()
                SrsSourcePolicy.candidates(file.name).forEach { choices.add(SrsSourcePolicy.label(it) to it) }
                if (!SrsSourcePolicy.protectedLocal(file.name)) choices.add("Custom URL" to null)
                choices.add("Local — no updates" to null)
                MaterialAlertDialogBuilder(this@AssetsActivity)
                    .setTitle("Assign source: ${file.name}")
                    .setItems(choices.map { it.first }.toTypedArray()) { _, index ->
                        val choice = choices[index]
                        if (choice.first == "Custom URL") {
                            val input = EditText(this@AssetsActivity).apply {
                                setSingleLine()
                                hint = "https://example.org/rules.srs"
                                setText(target.admission.source.orEmpty())
                            }
                            MaterialAlertDialogBuilder(this@AssetsActivity)
                                .setTitle("Custom HTTPS URL").setView(input)
                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                    confirmSource(target, input.text.toString().trim())
                                }.setNegativeButton(android.R.string.cancel, null).show()
                        } else confirmSource(target, choice.second)
                    }.setNegativeButton(android.R.string.cancel, null).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) alert(e.readableMessage).tryToShow()
            }
        }
    }

    private fun confirmSource(target: BackupAssets.SourceTarget, source: String?) {
        val valid = try { source?.let(SrsSourcePolicy::exact) }
        catch (e: Exception) { alert(e.readableMessage).tryToShow(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("Save update source?")
            .setMessage(target.admission.ticket.name + "\n\n" +
                (valid ?: "Local — no updates") +
                "\n\nThe installed SRS stays unchanged. Future updates use the selected source.")
            .setPositiveButton(android.R.string.ok) { _, _ ->
                runSourceOperation {
                    BackupAssets.assignSource(target, valid)
                    if (valid == null) "Local source saved. Automatic updates disabled."
                    else "Source saved. Use Update to download new contents."
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private suspend fun missingSourceTargets(): List<BackupAssets.SourceTarget> =
        withContext(Dispatchers.IO) {
            BackupAssets.withLock {
                val dir = SagerNet.application.externalAssets
                requireNotNull(dir.listFiles()) { "Cannot list SRS files" }
                    .filter { it.isFile && it.extension.equals("srs", true) && SrsSourcePolicy.candidates(it.name).isNotEmpty() }
                    .sortedBy { it.name }
                    .mapNotNull { file ->
                        runCatching {
                            val admission = BackupAssets.admission(file.name)
                            if (admission.source != null) null
                            else BackupAssets.sourceTarget(file.name).takeUnless { it.localOnly }
                        }.getOrNull()
                    }
            }
        }

    private fun chooseBulkSource() {
        if (loading) return
        MaterialAlertDialogBuilder(this).setTitle("Assign missing sources")
            .setItems(arrayOf("SagerNet", "RunetFreedom")) { _, index ->
                val provider = if (index == 0) 0 else 5
                lifecycleScope.launch {
                    try {
                        val targets = missingSourceTargets().filter {
                            SrsSourcePolicy.assignmentUrl(provider, it.admission.ticket.name) != null
                        }
                        if (loading || isFinishing || isDestroyed) return@launch
                        if (targets.isEmpty()) { snackbar("No eligible SRS without a source").show(); return@launch }
                        val selected = BooleanArray(targets.size)
                        MaterialAlertDialogBuilder(this@AssetsActivity)
                            .setTitle("Select SRS for " + if (provider == 0) "SagerNet" else "RunetFreedom")
                            .setMultiChoiceItems(targets.map { it.admission.ticket.name }.toTypedArray(), selected) { _, i, checked -> selected[i] = checked }
                            .setPositiveButton("Assign") { _, _ ->
                                val chosen = targets.filterIndexed { i, _ -> selected[i] }
                                if (chosen.isEmpty()) return@setPositiveButton
                                runSourceOperation {
                                    var assigned = 0
                                    var failed = 0
                                    for (target in chosen) {
                                        currentCoroutineContext().ensureActive()
                                        try {
                                            val url = requireNotNull(SrsSourcePolicy.assignmentUrl(provider, target.admission.ticket.name))
                                            if (BackupAssets.assignSource(target, url)) assigned++
                                        } catch (e: Exception) {
                                            if (e is CancellationException) throw e
                                            failed++
                                        }
                                    }
                                    "Assigned: $assigned, failed: $failed. Files unchanged; use Update All."
                                }
                            }.setNegativeButton(android.R.string.cancel, null).show()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!isFinishing && !isDestroyed) alert(e.readableMessage).tryToShow()
                    }
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun detectSources() {
        if (loading) return
        MaterialAlertDialogBuilder(this).setTitle("Detect missing sources")
            .setMessage("Download provider candidates for comparison. Only a unique matching SHA-256 assigns a source. Installed databases will not be replaced.")
            .setPositiveButton("Detect") { _, _ ->
                runSourceOperation {
                    val targets = missingSourceTargets()
                    var assigned = 0
                    var unresolved = 0
                    var failed = 0
                    for (target in targets) {
                        currentCoroutineContext().ensureActive()
                        try {
                            BackupAssets.requireCurrent(target.admission.ticket)
                            val file = File(SagerNet.application.externalAssets, target.admission.ticket.name)
                            val matches = mutableListOf<String>()
                            var uncertain = false
                            for (url in SrsSourcePolicy.candidates(file.name)) {
                                try {
                                    withDownloadedSrs<Unit>(file, url) { temp ->
                                        if (SrsMetadata.identity(temp) == target.identity) {
                                            require(temp.inputStream().buffered().use { io.nekohasekai.sagernet.fmt.SrsIntegrity.valid(it) }) { "Invalid SRS candidate" }
                                            matches.add(url)
                                        }
                                    }
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    // A nonexistent provider file is not a candidate;
                                    // other failures cannot prove a unique match.
                                    if (!e.message.orEmpty().contains("SRS HTTP status 404")) uncertain = true
                                }
                            }
                            currentCoroutineContext().ensureActive()
                            if (!uncertain && matches.size == 1) {
                                if (BackupAssets.assignSource(target, matches.single(), automatic = true)) assigned++
                            } else if (uncertain) failed++ else unresolved++
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            failed++
                        }
                    }
                    "Matched: $assigned, unresolved: $unresolved, failed: $failed. Installed files unchanged."
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Update only files whose original HTTPS download URL is recorded. */
    private fun updateAllInstalledSrs() {
        if (loading) return
        loading = true
        assetLoading.value = true
        layout.refreshLayout.isRefreshing = true
        lifecycleScope.launch {
            var updated = 0
            var unchanged = 0
            var skipped = 0
            val errors = mutableListOf<String>()
            try {
                withContext(Dispatchers.IO) {
                    val admissions = BackupAssets.withLock {
                        requireNotNull(SagerNet.application.externalAssets.listFiles()) { "Cannot list SRS files" }
                            .filter { it.isFile && it.extension.equals("srs", true) }
                            .map { it to runCatching { BackupAssets.admission(it.name) } }
                    }
                    admissions.forEach { (file, captured) ->
                        try {
                            val admission = captured.getOrThrow()
                            val url = admission.source?.let(SrsSourcePolicy::exact)
                            if (url == null) skipped++
                            else {
                                if (downloadRuleSetFromUrl(file, url, SrsSourcePolicy.label(url), admission)) updated++ else unchanged++
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            errors.add("${file.name}: ${e.message}")
                        }
                    }
                }
                val result = "Updated: $updated, unchanged: $unchanged, skipped (unknown source): $skipped, failed: ${errors.size}" + reconnectHint(updated)
                MaterialAlertDialogBuilder(this@AssetsActivity)
                    .setTitle("Update all installed SRS")
                    .setMessage(result + if (errors.isEmpty()) "" else "\n\n" + errors.take(8).joinToString("\n"))
                    .setPositiveButton(android.R.string.ok, null).show()
            } finally {
                runCatching { adapter.reloadAssets() }
                loading = false
        assetLoading.value = false
                layout.refreshLayout.isRefreshing = false
            }
        }
    }
    private fun reconnectHint(updated: Int): String =
        if (updated > 0) "\nReconnect an active VPN/ROOT session to apply all SRS changes." else ""

    private var loading = false

    private fun loadInstalledSets() {
        if (loading) return
        loading = true
        assetLoading.value = true
        layout.refreshLayout.isRefreshing = true
        lifecycleScope.launch {
            try {
                // Refresh the installed list only: ensureRuleSets may recreate deleted files.
                // Explicit downloads remain available from the toolbar and per-file actions.
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) alert(e.readableMessage).tryToShow()
            } finally {
                runCatching { adapter.reloadAssets() }.onFailure { Log.e("VladBoxSRS", "SRS refresh listing failed", it); if (!isFinishing && !isDestroyed) alert(it.readableMessage).tryToShow() }
                loading = false
        assetLoading.value = false
                layout.refreshLayout.isRefreshing = false
            }
        }
    }

    inner class AssetAdapter : RecyclerView.Adapter<AssetHolder>(), UndoSnackbarManager.Interface<File> {
        val assets = ArrayList<File>()
        private var allAssets = emptyList<File>()
        private var descriptions = emptyMap<String, String>()
        fun description(file: File): String = descriptions[file.name] ?: "SRS metadata unavailable"
        fun applyFilter() {
            assets.clear()
            assets.addAll(allAssets.filter { it.name.contains(assetQuery.value, ignoreCase = true) })
            notifyDataSetChanged()
        }

        suspend fun reloadAssets() {
            val dir = SagerNet.application.externalAssets
            val (files, metadata) = withContext(Dispatchers.IO) {
                Log.i("VladBoxSRS", "selected=${dir.absolutePath} exists=${dir.exists()} readable=${dir.canRead()} writable=${dir.canWrite()}")
                BackupAssets.withStableAssets {
                    val listed = dir.listFiles() ?: throw java.io.IOException("Cannot list SRS directory: ${dir.absolutePath} (exists=${dir.exists()}, readable=${dir.canRead()})")
                    val result = listed.filter { it.isFile && it.name.endsWith(".srs", true) }.sortedBy { it.name }
                    val descriptions = result.associate { file ->
                        val date = DateFormat.getDateFormat(app).format(Date(file.lastModified()))
                        val description = runCatching {
                            SrsMetadata.tile(BackupAssets.displayDescription(file.name))
                        }.getOrElse { "SRS metadata unavailable" }
                        file.name to "$description | " + getString(R.string.route_asset_modified, date)
                    }
                    Log.i("VladBoxSRS", "Found ${result.size} installed SRS files")
                    result to descriptions
                }
            }
            descriptions = metadata
            allAssets = files
            assetCount.value = files.size
            assetBytes.value = files.sumOf { it.length() }
            applyFilter()
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            AssetHolder(LayoutAssetItemBinding.inflate(layoutInflater, parent, false))
        override fun onBindViewHolder(holder: AssetHolder, position: Int) = holder.bind(assets[position])
        override fun getItemCount() = assets.size
        fun remove(index: Int) { assets.removeAt(index); notifyItemRemoved(index) }
        override fun undo(actions: List<Pair<Int, File>>) {
            actions.forEach { (index, file) -> assets.add(index, file); notifyItemInserted(index) }
        }
        override fun commit(actions: List<Pair<Int, File>>) {
            runOnDefaultDispatcher {
                io.nekohasekai.sagernet.database.BackupAssets.withLock {
                    actions.forEach { (_, file) ->
                        io.nekohasekai.sagernet.database.BackupAssets.delete(file.name)
                    }
                }
            }
        }
    }

    private val updating = mutableSetOf<File>()

    inner class AssetHolder(private val binding: LayoutAssetItemBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(file: File) {
            val version = adapter.description(file)
            io.nekohasekai.sagernet.ui.compose.installAssetTile(binding.root as androidx.compose.ui.platform.ComposeView,
                file.name, version, android.text.format.Formatter.formatFileSize(this@AssetsActivity, file.length()),
                file in updating, File(file.parentFile, "${file.nameWithoutExtension}.source-url.txt").isFile,
                assignSource = { chooseFileSource(file) }) {
                val position = bindingAdapterPosition
                if (position < 0 || !updating.add(file)) return@installAssetTile
                adapter.notifyItemChanged(position)
                lifecycleScope.launch {
                    try {
                        val changed = withContext(Dispatchers.IO) { downloadRuleSet(file) }
                        adapter.reloadAssets()
                        if (changed) snackbar("SRS updated." + reconnectHint(1)).show()
                        else snackbar("SRS unchanged").show()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (!isFinishing && !isDestroyed) alert(e.readableMessage).tryToShow()
                    } finally {
                        updating.remove(file)
                        val index = adapter.assets.indexOf(file)
                        if (index >= 0) adapter.notifyItemChanged(index)
                    }
                }
            }
        }
    }

    private suspend fun downloadRuleSet(file: File): Boolean {
        val admission = BackupAssets.admission(file.name)
        check(admission.exists) { "SRS no longer installed: ${file.name}" }
        val url = admission.source?.let(SrsSourcePolicy::exact)
            ?: error("No recorded download source for ${file.name}")
        return downloadRuleSetFromUrl(file, url, SrsSourcePolicy.label(url), admission)
    }

    private suspend fun downloadRuleSetFromUrl(file: File, source: String, label: String,
                                               admission: BackupAssets.Admission): Boolean {
        BackupAssets.requireCurrent(admission.ticket)
        return withDownloadedSrs(file, source) { temp ->
            val operation = currentCoroutineContext()
            runInterruptible { SrsCoreValidation.requireValid(temp) }
            BackupAssets.withLock {
                operation.ensureActive()
                BackupAssets.install(temp, file.name, SrsSourcePolicy.exact(source), label, admission.ticket)
            }
        }
    }

    private suspend fun <T> withDownloadedSrs(file: File, source: String, consume: suspend (File) -> T): T {
        val url = SrsSourcePolicy.exact(source)
        currentCoroutineContext().ensureActive()
        val temp = File.createTempFile("srs-", ".download", file.parentFile)
        try {
            // The cancellation handler can interrupt Go's network context even
            // while the synchronous gomobile call is running on Dispatchers.IO.
            suspendCancellableCoroutine<Unit> { continuation ->
                val download = Libcore.newSrsDownload()
                continuation.invokeOnCancellation { download.cancel() }
                try {
                    download.download(url, temp.absolutePath, DataStore.mixedPort)
                    continuation.resumeWith(Result.success(Unit))
                } catch (e: Exception) {
                    continuation.resumeWith(Result.failure(e))
                } finally { download.cancel() }
            }
            currentCoroutineContext().ensureActive()
            return consume(temp)
        } finally { temp.delete() }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }
    override fun onResume() { super.onResume(); loadInstalledSets() }
}
