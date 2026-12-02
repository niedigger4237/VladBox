package io.nekohasekai.sagernet.ui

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
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.database.preference.PublicDatabase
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
import io.nekohasekai.sagernet.ui.compose.HubTheme
import io.nekohasekai.sagernet.ui.compose.VladTopAppBar
import io.nekohasekai.sagernet.databinding.LayoutImportBinding
import io.nekohasekai.sagernet.databinding.LayoutProgressBinding
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.delay
import moe.matsuri.nb4a.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.*

class BackupFragment : NamedFragment() {

    override fun onCreateView(inflater: android.view.LayoutInflater, container: android.view.ViewGroup?, savedInstanceState: Bundle?): View =
        android.widget.FrameLayout(requireContext())

    override fun name0() = app.getString(R.string.backup)

    var content = ""
    private val exportSettings =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { data ->
            if (data != null) {
                runOnDefaultDispatcher {
                    try {
                        requireActivity().contentResolver.openOutputStream(
                            data
                        )!!.bufferedWriter().use {
                            it.write(content)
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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val root = view as android.view.ViewGroup
        root.removeAllViews()
        root.setPadding(0, 0, 0, 0)
        root.addView(ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                HubTheme {
                    var profiles by rememberSaveable { mutableStateOf(true) }
                    var rules by rememberSaveable { mutableStateOf(true) }
                    var settings by rememberSaveable { mutableStateOf(true) }
                    var assets by rememberSaveable { mutableStateOf(false) }
                    var busy by remember { mutableStateOf(false) }
                    var reset by rememberSaveable { mutableStateOf(false) }
                    Column(Modifier.fillMaxSize()) {
                        VladTopAppBar(title = stringResource(R.string.backup), onNavigation = {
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
                                            busy = true
                                            prepareBackup(profiles, rules, settings, assets, false) { busy = false }
                                        }, enabled = !busy && (profiles || rules || settings || assets), modifier = Modifier.weight(1f)) {
                                            Text(stringResource(R.string.action_export))
                                        }
                                        FilledTonalButton(onClick = {
                                            busy = true
                                            prepareBackup(profiles, rules, settings, assets, true) { busy = false }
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
                                    FilledTonalButton(onClick = { startFilesForResult(importFile, "*/*") },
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
                        confirmButton = { TextButton(onClick = {
                            reset = false
                            DataStore.configurationStore.reset()
                            triggerFullRestart(requireContext())
                        }) { Text(stringResource(R.string.yes)) } },
                        dismissButton = { TextButton(onClick = { reset = false }) { Text(stringResource(R.string.no)) } }
                    )
                }
            }
        }, android.view.ViewGroup.LayoutParams(-1, -1))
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

    private fun prepareBackup(profiles: Boolean, rules: Boolean, settings: Boolean, assets: Boolean, share: Boolean, done: () -> Unit) {
        runOnDefaultDispatcher {
            try {
                content = doBackup(profiles, rules, settings, assets)
                val name = "niefigger_hub_backup_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.json"
                if (share) {
                    val cacheFile = File(app.cacheDir, name)
                    cacheFile.writeText(content)
                    onMainDispatcher {
                        if (isAdded) startActivity(Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("application/json")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(app, BuildConfig.APPLICATION_ID + ".cache", cacheFile)),
                            app.getString(R.string.abc_shareactionprovider_share_with)))
                    }
                } else onMainDispatcher { if (isAdded) startFilesForResult(exportSettings, name) }
            } catch (e: Exception) {
                Logs.w(e)
                onMainDispatcher { if (isAdded) snackbar(e.readableMessage).show() }
            } finally {
                onMainDispatcher { done() }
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

    fun doBackup(profile: Boolean, rule: Boolean, setting: Boolean, assets: Boolean = false): String =
        RouteProfiles.withDependencyFence {
        val out = JSONObject().apply {
            put("version", 1)
            if (profile) {
                // Capture the group IDs and their member IDs in the same
                // database transaction, including concurrent refreshes.
                SagerDatabase.instance.runInTransaction {
                    put("profiles", JSONArray().apply {
                        SagerDatabase.proxyDao.getAll().forEach { put(it.toBase64Str()) }
                    })
                    put("groups", JSONArray().apply {
                        SagerDatabase.groupDao.allGroups().forEach { put(it.toBase64Str()) }
                    })
                }
            }
            if (rule) {
                val snapshot = RouteProfiles.backupSnapshot()
                val active = snapshot.profiles.first { it.id == snapshot.selected }
                // Keep the active-only fields for older readers of version 1.
                put("routingProfilesV1", JSONObject(RouteProfiles.encodeBackup(snapshot)))
                put("dnsRulesV1", JSONArray(active.dnsRulesJson ?: "[]"))
                put("rules", JSONArray().apply {
                    active.rules.forEach {
                        put(it.toBase64Str())
                    }
                })
            }
            if (setting) {
                put("settings", JSONArray().apply {
                    PublicDatabase.kvPairDao.all().filter { BackupRuntimePolicy.exportable(it.key) && it.key != "activeDnsRulesV1" }.forEach {
                        put(it.toBase64Str())
                    }
                })
            }
            if (assets) put("assetsV1", BackupAssets.encode(BackupAssets.capture()))
        }
        out.toStringPretty().also {
            require(it.length <= BackupImportPlan.MAX_FILE_CHARS) { "Backup exceeds supported size" }
        }
    }

    val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
        if (file != null) {
            runOnDefaultDispatcher {
                startImport(file)
            }
        }
    }

    suspend fun startImport(file: Uri) {
        val fileName = requireContext().contentResolver.query(file, null, null, null, null)
            ?.use { cursor ->
                cursor.moveToFirst()
                cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME).let(cursor::getString)
            }
            ?.takeIf { it.isNotBlank() } ?: file.pathSegments.last()
            .substringAfterLast('/')
            .substringAfter(':')

        if (!fileName.endsWith(".json")) {
            onMainDispatcher {
                snackbar(getString(R.string.backup_not_file, fileName)).show()
            }
            return
        }

        suspend fun invalid() = onMainDispatcher {
            onMainDispatcher {
                snackbar(getString(R.string.invalid_backup_file)).show()
            }
        }

        val content = try {
            JSONObject((requireContext().contentResolver.openInputStream(file) ?: return).use {
                it.bufferedReader().use { reader ->
                    BackupImportPlan.readBounded(reader)
                }
            }).also { BackupImportPlan.validateEnvelope(it) }
        } catch (e: Exception) {
            Logs.w(e)
            invalid()
            return
        }
        onMainDispatcher {
            val import = LayoutImportBinding.inflate(layoutInflater)
            if (!content.has("profiles")) {
                import.backupConfigurations.isVisible = false
            }
            if (!content.has("rules")) {
                import.backupRules.isVisible = false
            }
            if (!content.has("settings")) {
                import.backupSettings.isVisible = false
            }
            import.backupAssets.isVisible = content.has("assetsV1")
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_import)
                .setView(import.root)
                .setPositiveButton(R.string.backup_import) { _, _ ->
                    val selectedProfiles = import.backupConfigurations.isVisible && import.backupConfigurations.isChecked
                    val selectedRules = import.backupRules.isVisible && import.backupRules.isChecked
                    val selectedSettings = import.backupSettings.isVisible && import.backupSettings.isChecked
                    val selectedAssets = import.backupAssets.isVisible && import.backupAssets.isChecked
                    val binding = LayoutProgressBinding.inflate(layoutInflater)
                    binding.content.text = getString(R.string.backup_importing)
                    val dialog = AlertDialog.Builder(requireContext())
                        .setView(binding.root)
                        .setCancelable(false)
                        .show()
                    runOnDefaultDispatcher {
                        runCatching {
                            val plan = BackupImportPlan.decode(content, selectedProfiles, selectedRules, selectedSettings, selectedAssets)
                            // Do not interrupt the active VPN for an invalid file.
                            BackupRestore.validateDependencies(plan)
                            val gate = BackupRestoreGate.tryAcquire()
                                ?: error("Another restore or service start is in progress")
                            gate.use {
                                stopBeforeRestore()
                                BackupRestore.apply(plan)
                                io.nekohasekai.sagernet.BootReceiver.enabled =
                                    DataStore.persistAcrossReboot ||
                                        io.nekohasekai.sagernet.bg.root.RootBoot.adoptionEnabled()
                            }
                            // Existing WorkManager job must reflect restored subscription settings.
                            runCatching { io.nekohasekai.sagernet.bg.SubscriptionUpdater.reconfigureUpdater() }
                                .onFailure { Logs.w(it) }
                            triggerFullRestart(requireContext())
                        }.onFailure {
                            Logs.w(it)
                            onMainDispatcher {
                                alert(it.readableMessage).tryToShow()
                            }
                        }

                        onMainDispatcher {
                            dialog.dismiss()
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private suspend fun stopBeforeRestore() {
        val activity = requireActivity() as MainActivity
        val binder = activity.connection.service ?: error("Cannot verify VPN service state")
        SagerNet.stopService()
        // Finite, operation-scoped wait only. No persistent observer or timer.
        // A binder failure or timeout aborts before any database changes.
        kotlinx.coroutines.withTimeout(120_000L) {
            while (binder.state != io.nekohasekai.sagernet.bg.BaseService.State.Stopped.ordinal) {
                kotlinx.coroutines.delay(100L)
            }
        }
        // A stopped Android binder does not prove a detached ROOT supervisor
        // or its service.d monitor has stopped. Fail closed for existing runtime.
        val runtime = io.nekohasekai.sagernet.bg.root.RootRuntimeLayout.base
        val hasRootRuntime = java.io.File(runtime, "run").exists() ||
            java.io.File(runtime, "boot").exists() ||
            java.io.File(runtime, "boot-inputs").exists()
        if (hasRootRuntime || DataStore.configurationStore.getBoolean("startOnBoot", false)) {
            check(io.nekohasekai.sagernet.bg.root.RootDaemon.confirmStoppedForRestore()) {
                "ROOT cleanup not confirmed; stop or recover the native session before restoring"
            }
        }
    }
}
