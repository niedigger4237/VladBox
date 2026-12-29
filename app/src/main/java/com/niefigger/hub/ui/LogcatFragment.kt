package com.niefigger.hub.ui

import com.niefigger.hub.util.documents.exportDocumentError
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import com.niefigger.hub.bg.core.SessionDiagnostics
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.niefigger.hub.R
import com.niefigger.hub.util.logging.readableMessage
import com.niefigger.hub.ui.feedback.snackbar
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.util.documents.CreateExportDocument
import com.niefigger.hub.util.documents.ensureExportExtension
import com.niefigger.hub.ui.compose.HubTheme
import com.niefigger.hub.ui.compose.HubTopAppBar
import libcore.Libcore
import com.niefigger.hub.util.logging.GeneratorLogPolicy
import androidx.compose.foundation.horizontalScroll
import com.niefigger.hub.util.diagnostics.SendLog
import com.niefigger.hub.subscription.http.SubscriptionSnapshot
import com.niefigger.hub.util.android.app

class LogcatFragment : ToolbarFragment() {
    private val logs = mutableStateOf("")
    private val busy = mutableStateOf(false)
    private val diagnosticObservation = mutableStateOf<SessionDiagnosticObservation?>(null)
    private val diagnosticBusy = mutableStateOf(false)
    private var diagnosticJob: Job? = null
    private var diagnosticGeneration = 0L

    private val saveLog = registerForActivityResult(CreateExportDocument()) { uri ->
        if (uri != null) {
            val resolver = requireContext().contentResolver
            lifecycleScope.launch {
                busy.value = true
                try {
                    withContext(Dispatchers.IO) {
                        val file = SendLog.createLogFile("NieFigger-Hub")
                        try {
                            val destination = resolver.ensureExportExtension(uri, "export.log")
                            val output = resolver.openOutputStream(destination, "wt") ?: error("Cannot open destination")
                            output.use { stream -> file.inputStream().use { it.copyTo(stream) } }
                        } finally { file.delete() }
                    }
                    if (isAdded) snackbar(getString(R.string.logs_saved)).show()
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (isAdded) snackbar(requireContext().exportDocumentError(e)).show()
                } finally { busy.value = false }
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            layoutParams = ViewGroup.LayoutParams(-1, -1)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (view as ComposeView).setContent {
            HubTheme {
                var query by remember { mutableStateOf("") }
                var errorsOnly by remember { mutableStateOf(false) }
                var source by remember { mutableStateOf(GeneratorLogPolicy.Filter.ALL) }
                var follow by remember { mutableStateOf(true) }
                var confirmClear by remember { mutableStateOf(false) }
                var diagnosticsOpen by remember { mutableStateOf(false) }
                var exportMenu by remember { mutableStateOf(false) }
                val scroll = rememberScrollState()
                val lines = remember(logs.value, query, errorsOnly, source) {
                    logs.value.lineSequence().filter { GeneratorLogPolicy.matches(it, source) && it.contains(query, ignoreCase = true) &&
                        (!errorsOnly || it.contains("ERROR[") || it.contains("[Error]") || it.contains("WARN[") || it.contains("[Warning]")) }.toList()
                }
                val colors = MaterialTheme.colorScheme
                val annotated = remember(lines, colors) {
                    buildAnnotatedString {
                        lines.forEachIndexed { index, line ->
                            val color = when {
                                line.contains("ERROR[") || line.contains("[Error]") -> colors.error
                                line.contains("WARN[") || line.contains("[Warning]") -> colors.tertiary
                                line.contains("INFO[") || line.contains("[Info]") -> colors.primary
                                else -> colors.onSurface
                            }
                            withStyle(SpanStyle(color = color)) { append(line) }
                            if (index != lines.lastIndex) append('\n')
                        }
                    }
                }
                LaunchedEffect(lines, follow) { if (follow) scroll.scrollTo(scroll.maxValue) }
                Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                    HubTopAppBar(title = getString(R.string.menu_log),
                        onNavigation = { (requireActivity() as MainActivity).binding.drawerLayout.openDrawer(androidx.core.view.GravityCompat.START) },
                        onBack = if ((requireActivity() as MainActivity).canReturnFromGeneratorLogs)
                            ({ requireActivity().onBackPressedDispatcher.onBackPressed() }) else null,
                        content = {
                            IconButton(onClick = { reloadSession() }, enabled = !busy.value) { Icon(painterResource(R.drawable.ic_baseline_refresh_24), getString(R.string.group_update)) }
                            Box {
                                IconButton(onClick = { exportMenu = true }, enabled = !busy.value) {
                                    Icon(painterResource(R.drawable.baseline_send_24), "Export logs")
                                }
                                DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                                    DropdownMenuItem(text = { Text(getString(R.string.logs_share)) }, onClick = { exportMenu = false; shareLogs() })
                                    DropdownMenuItem(text = { Text(getString(R.string.logs_save_to_device)) }, onClick = {
                                        exportMenu = false
                                        saveLog.launch("niefigger_hub_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())}.log")
                                    })
                                }
                            }
                            IconButton(onClick = { confirmClear = true }, enabled = !busy.value) { Icon(painterResource(R.drawable.baseline_delete_sweep_24), getString(R.string.clear_logcat)) }
                        })
                    OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(getString(R.string.logs_search)) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !errorsOnly, onClick = { errorsOnly = false }, label = { Text(getString(R.string.ui_all)) })
                        FilterChip(selected = errorsOnly, onClick = { errorsOnly = true }, label = { Text(getString(R.string.logs_warnings_errors)) })
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GeneratorLogPolicy.Filter.entries.forEach { filter ->
                            FilterChip(selected = source == filter, onClick = { source = filter }, label = {
                                Text(when (filter) {
                                    GeneratorLogPolicy.Filter.ALL -> getString(R.string.generator_tool_logs_all)
                                    GeneratorLogPolicy.Filter.WARP -> "WARP"
                                    GeneratorLogPolicy.Filter.PROTON -> "Proton"
                                    GeneratorLogPolicy.Filter.OTHER -> getString(R.string.generator_tool_logs_other)
                                })
                            })
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(getString(R.string.generator_tool_logs_follow), Modifier.weight(1f))
                        Switch(checked = follow, onCheckedChange = { follow = it })
                    }
                    TextButton(onClick = { diagnosticsOpen = true; reloadDiagnostics() },
                        modifier = Modifier.padding(horizontal = 16.dp)) {
                        Text(getString(R.string.session_diag_title))
                    }
                    if (busy.value) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Surface(Modifier.weight(1f).fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large, color = colors.surfaceVariant.copy(alpha = .35f)) {
                        SelectionContainer {
                            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(12.dp)) {
                                if (annotated.isEmpty()) Text(getString(R.string.logs_empty), color = colors.onSurfaceVariant)
                                else Text(annotated, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
                            }
                        }
                    }
                }
                if (diagnosticsOpen) {
                    val host = requireActivity() as MainActivity
                    val sessionIds = remember(host) { host.diagnosticSessionIds() }
                    val activeSessionId by sessionIds.collectAsState(initial = host.diagnosticActiveSessionId())
                    val presentation = diagnosticObservation.value?.forSession(activeSessionId)
                    SessionDiagnosticsDialog(
                        presentation = presentation, busy = diagnosticBusy.value,
                        onRefresh = { reloadDiagnostics() },
                        onShare = { shareDiagnostics() },
                        onClose = { diagnosticsOpen = false; closeDiagnostics() },
                    )
                }
                if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
                    title = { Text(getString(R.string.clear_logcat)) },
                    confirmButton = { TextButton(onClick = { confirmClear = false; clearLogs() }) { Text(getString(android.R.string.ok)) } },
                    dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(getString(android.R.string.cancel)) } })
            }
        }
        reloadSession()
    }

    private fun closeDiagnostics() {
        diagnosticGeneration++
        diagnosticJob?.cancel()
        diagnosticJob = null
        diagnosticObservation.value = null
        diagnosticBusy.value = false
    }

    override fun onDestroyView() {
        closeDiagnostics()
        super.onDestroyView()
    }

    private fun unavailableObservation() =
        SessionDiagnosticObservation(null, System.currentTimeMillis(), SessionDiagnostics.unavailable())

    private fun reloadDiagnostics() {
        closeDiagnostics()
        val generation = diagnosticGeneration
        val connection = (activity as? MainActivity)?.connection
        val binder = connection?.service
        if (binder == null) {
            diagnosticObservation.value = unavailableObservation()
            return
        }
        diagnosticBusy.value = true
        diagnosticJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val observation = withContext(Dispatchers.IO) {
                    val id = binder.getSelectorSessionId()
                    val snapshot = if (id <= 0L) SessionDiagnostics.unavailable()
                    else {
                        val result = SessionDiagnostics.decode(binder.getLocalSessionDiagnostics(id))
                        if (binder.getSelectorSessionId() == id) result else SessionDiagnostics.unavailable()
                    }
                    SessionDiagnosticObservation(id.coerceAtLeast(0L), System.currentTimeMillis(), snapshot)
                }
                if (generation == diagnosticGeneration) {
                    val current = (activity as? MainActivity)?.connection
                    diagnosticObservation.value = if (current === connection && current?.service === binder)
                        observation else unavailableObservation()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == diagnosticGeneration) diagnosticObservation.value = unavailableObservation()
            } finally {
                if (generation == diagnosticGeneration) diagnosticBusy.value = false
            }
        }
    }

    private fun shareDiagnostics() {
        val host = activity as? MainActivity ?: return
        // Re-evaluate the current session at the click, rather than exporting
        // the snapshot held by the previous Compose frame.
        val current = diagnosticObservation.value?.forSession(host.diagnosticActiveSessionId())
        val report = SessionDiagnosticReport.build(current, diagnosticBusy.value)
        if (report == null) {
            snackbar(getString(R.string.session_diag_share_refresh)).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, report)
        }
        try {
            startActivity(Intent.createChooser(send, getString(R.string.session_diag_share)))
        } catch (_: ActivityNotFoundException) {
            snackbar(getString(R.string.session_diag_share_failed)).show()
        } catch (_: SecurityException) {
            snackbar(getString(R.string.session_diag_share_failed)).show()
        }
    }

    private fun reloadSession() = viewLifecycleOwner.lifecycleScope.launch {
        busy.value = true
        try {
            logs.value = withContext(Dispatchers.IO) {
                val counts = SubscriptionSnapshot(app.cacheDir).read()
                val summary = counts?.let { "Last committed subscription: " + it.summary() + "\n" }.orEmpty()
                summary + String(SendLog.getHubLog(50 * 1024))
            }
        }
        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; snackbar(e.readableMessage).show() }
        finally { busy.value = false }
    }

    private fun clearLogs() = viewLifecycleOwner.lifecycleScope.launch {
        busy.value = true
        try {
            withContext(Dispatchers.IO) {
                SubscriptionSnapshot(app.cacheDir).clear()
                Libcore.hubLogClear()
                Runtime.getRuntime().exec("/system/bin/logcat -c")
            }
            logs.value = ""
        } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; snackbar(e.readableMessage).show() }
        finally { busy.value = false }
    }

    private fun shareLogs() {
        val context = requireContext()
        runOnDefaultDispatcher { SendLog.sendLog(context, "NieFigger-Hub") }
    }
}
