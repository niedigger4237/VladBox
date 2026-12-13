package com.niefigger.hub.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.provider.OpenableColumns
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jakewharton.processphoenix.ProcessPhoenix
import com.niefigger.hub.BuildConfig
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.*
import com.niefigger.hub.database.preference.KeyValuePair
import com.niefigger.hub.database.preference.PublicDatabase
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.niefigger.hub.ui.compose.HubTheme
import com.niefigger.hub.ui.compose.HubTopAppBar
import com.niefigger.hub.ui.backup.BackupExportState
import com.niefigger.hub.ui.backup.BackupImportState
import com.niefigger.hub.databinding.LayoutImportBinding
import com.niefigger.hub.databinding.LayoutProgressBinding
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.logging.readableMessage
import com.niefigger.hub.ui.feedback.snackbar
import com.niefigger.hub.ui.documents.startFilesForResult
import com.niefigger.hub.ui.connection.triggerFullRestart
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.coroutines.onMainDispatcher
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.ui.feedback.alert
import com.niefigger.hub.ui.feedback.tryToShow
import kotlinx.coroutines.delay
import com.niefigger.hub.util.Util
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.*
import kotlinx.coroutines.ensureActive

class BackupFragment : NamedFragment() {

    override fun onCreateView(inflater: android.view.LayoutInflater, container: android.view.ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(-1, -1)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }

    override fun name0() = app.getString(R.string.backup)

    private val exportState = BackupExportState()
    private val importState = BackupImportState()
    private var importOrigin: View? = null
    private var importDialog: AlertDialog? = null
    private var restoreDialog: AlertDialog? = null
    private val backupBusy get() = exportState.busy || importState.busy

    private fun canShowResult(origin: View?): Boolean =
        origin != null && view === origin && isAdded

    private val exportSettings =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { data ->
            val request = exportState.takeDestination()
            val origin = view
            if (request == null) {
                if (data != null && canShowResult(origin)) snackbar(getString(R.string.backup_export_expired)).show()
            } else if (data == null) {
                request.file.delete()
                exportState.finish(request.ticket)
            } else {
                runOnDefaultDispatcher {
                    try {
                        val resolver = app.contentResolver
                        request.file.inputStream().use { input ->
                            requireNotNull(resolver.openOutputStream(data, "wt")).use { output ->
                                input.copyTo(output)
                            }
                        }
                        onMainDispatcher {
                            if (canShowResult(origin) && exportState.owns(request.ticket))
                                snackbar(getString(R.string.action_export_msg)).show()
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            if (canShowResult(origin) && exportState.owns(request.ticket)) snackbar(e.readableMessage).show()
                        }
                    } finally {
                        request.file.delete()
                        onMainDispatcher { exportState.finish(request.ticket) }
                    }
                }
            }
        }

    override fun onDestroyView() {
        importOrigin = null
        importState.detachView()
        importDialog?.dismiss()
        importDialog = null
        restoreDialog?.dismiss()
        restoreDialog = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        importState.close()
        exportState.close()?.delete()
        super.onDestroy()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        (view as ComposeView).setContent {
            HubTheme {
                var profiles by rememberSaveable { mutableStateOf(true) }
                var rules by rememberSaveable { mutableStateOf(true) }
                var settings by rememberSaveable { mutableStateOf(true) }
                var assets by rememberSaveable { mutableStateOf(false) }
                val busy = backupBusy
                var reset by rememberSaveable { mutableStateOf(false) }
                Column(Modifier.fillMaxSize()) {
                    HubTopAppBar(title = stringResource(R.string.backup), onNavigation = {
                        (requireActivity() as MainActivity).binding.drawerLayout.openDrawer(androidx.core.view.GravityCompat.START)
                    })
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.action_export), style = MaterialTheme.typography.titleLarge)
                                BackupChoice(stringResource(R.string.backup_groups_and_configurations), profiles, !busy) { profiles = it }
                                BackupChoice(stringResource(R.string.backup_rules), rules, !busy) { rules = it }
                                BackupChoice(stringResource(R.string.backup_settings), settings, !busy) { settings = it }
                                BackupChoice(stringResource(R.string.backup_assets), assets, !busy) { assets = it }
                                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        prepareBackup(profiles, rules, settings, assets, false)
                                    }, enabled = !busy && (profiles || rules || settings || assets), modifier = Modifier.weight(1f)) {
                                        Text(stringResource(R.string.action_export))
                                    }
                                    FilledTonalButton(onClick = {
                                        prepareBackup(profiles, rules, settings, assets, true)
                                    }, enabled = !busy && (profiles || rules || settings || assets), modifier = Modifier.weight(1f)) {
                                        Text(stringResource(R.string.share))
                                    }
                                }
                            }
                        }
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(R.string.backup_import), style = MaterialTheme.typography.titleLarge)
                                Text(stringResource(R.string.backup_summary), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                FilledTonalButton(onClick = { launchImport() },
                                    enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.action_import_file))
                                }
                            }
                        }
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                TextButton(onClick = { reset = true }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                                    Text(stringResource(R.string.reset_settings))
                                }
                            }
                        }
                        Spacer(Modifier.height(160.dp))
                    }
                }
                if (reset) androidx.compose.material3.AlertDialog(
                    onDismissRequest = { reset = false },
                    title = { Text(stringResource(R.string.confirm)) },
                    text = { Text(stringResource(R.string.reset_settings_message)) },
                    confirmButton = { TextButton(enabled = !busy, onClick = {
                        reset = false
                        if (backupBusy) return@TextButton
                        DataStore.configurationStore.reset()
                        triggerFullRestart(requireContext())
                    }) { Text(stringResource(R.string.yes)) } },
                    dismissButton = { TextButton(onClick = { reset = false }) { Text(stringResource(R.string.no)) } }
                )
            }
        }
    }

    @Composable
    private fun BackupChoice(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked, onCheckedChange = null, enabled = enabled)
            Spacer(Modifier.width(20.dp))
            Text(label, modifier = Modifier.weight(1f))
        }
    }

    private fun prepareBackup(profiles: Boolean, rules: Boolean, settings: Boolean, assets: Boolean, share: Boolean) {
        val origin = view ?: return
        if (importState.busy) return
        val ticket = exportState.begin() ?: return
        runOnDefaultDispatcher {
            var keepPending = false
            try {
                val name = "niefigger_hub_backup_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.json"
                app.cacheDir.listFiles()?.filter {
                    it.name.startsWith("niefigger_hub_backup-") && it.name.endsWith(".json") &&
                        System.currentTimeMillis() - it.lastModified() > 24 * 60 * 60 * 1000L
                }?.forEach { it.delete() }
                val cacheFile = File.createTempFile("niefigger_hub_backup-", ".json", app.cacheDir)
                var handedOff = false
                try {
                    cacheFile.bufferedWriter().use { output ->
                        android.util.JsonWriter(BackupBoundedWriter(output, BackupImportPlan.MAX_FILE_CHARS)).use { writer ->
                            writeBackup(writer, profiles, rules, settings, assets)
                        }
                    }
                    onMainDispatcher {
                        if (!canShowResult(origin) || !exportState.owns(ticket)) return@onMainDispatcher
                        if (share) {
                            startActivity(Intent.createChooser(
                                Intent(Intent.ACTION_SEND).setType("application/json")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(app, BuildConfig.APPLICATION_ID + ".cache", cacheFile)),
                                app.getString(R.string.abc_shareactionprovider_share_with)))
                        } else {
                            check(exportState.awaitDestination(ticket, cacheFile)) { "Another export is pending" }
                            try { startFilesForResult(exportSettings, name) }
                            catch (e: Exception) {
                                exportState.takeDestination()
                                throw e
                            }
                            keepPending = true
                        }
                        handedOff = true
                    }
                } finally {
                    if (!handedOff) cacheFile.delete()
                }
            } catch (e: Exception) {
                Logs.w(e)
                onMainDispatcher {
                    if (canShowResult(origin) && exportState.owns(ticket)) snackbar(e.readableMessage).show()
                }
            } finally {
                if (!keepPending) onMainDispatcher { exportState.finish(ticket) }
            }
        }
    }

    fun Parcelable.toBase64Str(): String {
        val parcel = Parcel.obtain()
        try {
            writeToParcel(parcel, 0)
            return Util.b64EncodeUrlSafe(parcel.marshall())
        } finally {
            parcel.recycle()
        }
    }

    private fun writeBackup(writer: android.util.JsonWriter, profile: Boolean, rule: Boolean,
                            setting: Boolean, assets: Boolean) = RouteProfiles.withDependencyFence {
        writer.beginObject()
        if (profile) {
            HubDatabase.instance.runInTransaction {
                val profiles = HubDatabase.proxyDao.getAll()
                val groups = HubDatabase.groupDao.allGroups()
                val selections = SelectionBackup.encode(profiles, groups, UserAutoSelectStore.checkpoint())
                writer.name("version").value(if (selections.isEmpty()) 1L else 2L)
                writer.name("profiles").beginArray()
                profiles.filterNot { it.type == ProxyEntity.TYPE_USER_AUTO_SELECT }.forEach {
                    writer.value(it.toBase64Str())
                }
                writer.endArray()
                writer.name("groups").beginArray()
                groups.forEach { writer.value(it.toBase64Str()) }
                writer.endArray()
                if (selections.isNotEmpty()) {
                    writer.name(SelectionBackup.SECTION).beginArray()
                    selections.forEach { writer.value(it) }
                    writer.endArray()
                }
            }
        } else writer.name("version").value(1L)
        if (rule) {
            val snapshot = RouteProfiles.backupSnapshot()
            val active = snapshot.profiles.first { it.id == snapshot.selected }
            // Only these relatively small sections are held as JSON trees.
            writer.name("routingProfilesV1")
            BackupJson.write(writer, JSONObject(RouteProfiles.encodeBackup(snapshot)))
            writer.name("dnsRulesV1")
            BackupJson.write(writer, JSONArray(active.dnsRulesJson ?: "[]"))
            writer.name("rules").beginArray()
            active.rules.forEach { writer.value(it.toBase64Str()) }
            writer.endArray()
        }
        if (setting) {
            writer.name("settings").beginArray()
            PublicDatabase.kvPairDao.all().filter {
                BackupRuntimePolicy.exportable(it.key) && it.key != "activeDnsRulesV1"
            }.forEach { writer.value(it.toBase64Str()) }
            writer.endArray()
        }
        if (assets) {
            writer.name("assetsV1")
            BackupAssets.writeJson(writer, BackupAssets.capture())
        }
        writer.endObject()
        Unit
    }

    private fun launchImport() {
        val origin = view ?: return
        if (backupBusy) return
        val ticket = importState.begin() ?: return
        importOrigin = origin
        try {
            startFilesForResult(importFile, "*/*")
        } catch (e: Exception) {
            importOrigin = null
            importState.cancel(ticket)
            if (canShowResult(origin)) snackbar(e.readableMessage).show()
        }
    }

    private val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
        val ticket = importState.receive() ?: return@registerForActivityResult
        val origin = importOrigin
        importOrigin = null
        if (file == null || !canShowResult(origin) || exportState.busy) {
            importState.cancel(ticket)
            return@registerForActivityResult
        }
        runOnDefaultDispatcher { startImport(file, ticket, checkNotNull(origin)) }
    }

    private suspend fun startImport(file: Uri, ticket: BackupImportState.Ticket, origin: View) {
        var handedOff = false
        try {
            val resolver = app.contentResolver
            val fileName = resolver.query(file, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    .takeIf { it >= 0 }?.let(cursor::getString) else null
            }?.takeIf { it.isNotBlank() } ?: file.pathSegments.lastOrNull().orEmpty()
                .substringAfterLast('/').substringAfter(':')
            if (!fileName.endsWith(".json")) {
                onMainDispatcher {
                    if (canShowResult(origin)) snackbar(getString(R.string.backup_not_file, fileName)).show()
                }
                return
            }
            val content = JSONObject(requireNotNull(resolver.openInputStream(file)).use {
                it.bufferedReader().use { reader -> BackupImportPlan.readBounded(reader) }
            }).also { BackupImportPlan.validateEnvelope(it) }
            onMainDispatcher {
                if (!canShowResult(origin) || !importState.ready(ticket)) return@onMainDispatcher
                showImportConfirmation(content, ticket, origin)
                handedOff = true
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
            onMainDispatcher {
                if (canShowResult(origin)) snackbar(getString(R.string.invalid_backup_file)).show()
            }
        } finally {
            if (!handedOff) onMainDispatcher { importState.cancel(ticket) }
        }
    }

    private fun showImportConfirmation(content: JSONObject, ticket: BackupImportState.Ticket, origin: View) {
        val import = LayoutImportBinding.inflate(layoutInflater)
        if (!content.has("profiles")) import.backupConfigurations.isVisible = false
        if (!content.has("rules")) import.backupRules.isVisible = false
        if (!content.has("settings")) import.backupSettings.isVisible = false
        import.backupAssets.isVisible = content.has("assetsV1")
        importDialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_import)
            .apply { if (content.has("profiles")) setMessage(R.string.ase_restore_replace) }
            .setView(import.root)
            .setPositiveButton(R.string.backup_import) { _, _ ->
                if (!canShowResult(origin)) {
                    importState.cancel(ticket)
                    return@setPositiveButton
                }
                val binder = (activity as? MainActivity)?.connection?.service
                if (binder == null) {
                    importState.cancel(ticket)
                    alert(getString(R.string.backup_service_state_unknown)).tryToShow()
                    return@setPositiveButton
                }
                val selectedProfiles = import.backupConfigurations.isVisible && import.backupConfigurations.isChecked
                val selectedRules = import.backupRules.isVisible && import.backupRules.isChecked
                val selectedSettings = import.backupSettings.isVisible && import.backupSettings.isChecked
                val selectedAssets = import.backupAssets.isVisible && import.backupAssets.isChecked
                if (!importState.confirm(ticket)) return@setPositiveButton
                val dialog = try {
                    val binding = LayoutProgressBinding.inflate(layoutInflater)
                    binding.content.text = getString(R.string.backup_importing)
                    AlertDialog.Builder(requireContext()).setView(binding.root).setCancelable(false).show()
                } catch (e: Exception) {
                    importState.finish(ticket)
                    Logs.w(e)
                    if (canShowResult(origin)) alert(e.readableMessage).tryToShow()
                    return@setPositiveButton
                }
                restoreDialog = dialog
                runOnDefaultDispatcher {
                    try {
                        val plan = BackupImportPlan.decode(content, selectedProfiles, selectedRules, selectedSettings, selectedAssets)
                        // Do not interrupt the active VPN for an invalid file.
                        BackupRestore.validateDependencies(plan)
                        val gate = BackupRestoreGate.tryAcquire()
                            ?: error(getString(R.string.backup_restore_already_busy))
                        gate.use {
                            stopBeforeRestore(binder)
                            val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
                            BackupRestore.apply(plan) { job?.ensureActive() }
                            com.niefigger.hub.BootReceiver.enabled =
                                DataStore.persistAcrossReboot ||
                                    com.niefigger.hub.bg.root.RootBoot.adoptionEnabled()
                        }
                        // Existing WorkManager job must reflect restored subscription settings.
                        runCatching { com.niefigger.hub.bg.SubscriptionUpdater.reconfigureUpdater() }
                            .onFailure { Logs.w(it) }
                        triggerFullRestart(app)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            if (canShowResult(origin)) alert(e.readableMessage).tryToShow()
                        }
                    } finally {
                        onMainDispatcher {
                            if (restoreDialog === dialog) {
                                restoreDialog = null
                                dialog.dismiss()
                            }
                            importState.finish(ticket)
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create().also { dialog ->
                dialog.setOnDismissListener {
                    importState.cancel(ticket)
                    if (importDialog === dialog) importDialog = null
                }
                dialog.show()
            }
    }

    private suspend fun stopBeforeRestore(binder: com.niefigger.hub.aidl.IHubService) {
        NieFiggerHub.stopService()
        // Finite, operation-scoped wait only. No persistent observer or timer.
        // A binder failure or timeout aborts before any database changes.
        kotlinx.coroutines.withTimeout(120_000L) {
            while (binder.state != com.niefigger.hub.bg.BaseService.State.Stopped.ordinal) {
                kotlinx.coroutines.delay(100L)
            }
        }
        // A stopped Android binder does not prove a detached ROOT supervisor
        // or its service.d monitor has stopped. Fail closed for existing runtime.
        val runtime = com.niefigger.hub.bg.root.RootRuntimeLayout.base
        val hasRootRuntime = java.io.File(runtime, "run").exists() ||
            java.io.File(runtime, "boot").exists() ||
            java.io.File(runtime, "boot-inputs").exists()
        if (hasRootRuntime || DataStore.configurationStore.getBoolean("startOnBoot", false)) {
            check(com.niefigger.hub.bg.root.RootDaemon.confirmStoppedForRestore()) {
                "ROOT cleanup not confirmed; stop or recover the native session before restoring"
            }
        }
    }
}
