package com.niefigger.hub.ui

import com.niefigger.hub.util.documents.exportDocumentError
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
                var exportMenu by remember { mutableStateOf(false) }
                val scroll = rememberScrollState()
                val lines = remember(logs.value, query, errorsOnly, source) {
                    logs.value.lineSequence().filter { GeneratorLogPolicy.matches(it, source) && it.contains(query, ignoreCase = true) &&
                        (!errorsOnly || GeneratorLogPolicy.handshakeFailure(it) || it.contains("ERROR[") || it.contains("[Error]") || it.contains("WARN[") || it.contains("[Warning]")) }.toList()
                }
                val colors = MaterialTheme.colorScheme
                val annotated = remember(lines, colors, source) {
                    buildAnnotatedString {
                        lines.forEachIndexed { index, line ->
                            if (source == GeneratorLogPolicy.Filter.HANDSHAKE) {
                                GeneratorLogPolicy.handshakeStage(line)?.let {
                                    append(if (it.startsWith("HD5 ")) "MASQUE H3 · HD5" else handshakeLabel(it))
                                    append(" · ")
                                }
                            }
                            val color = when {
                                GeneratorLogPolicy.handshakeFailure(line) -> colors.error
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
                                    GeneratorLogPolicy.Filter.MASQUE -> "MASQUE"
                                    GeneratorLogPolicy.Filter.PROTON -> "Proton"
                                    GeneratorLogPolicy.Filter.HANDSHAKE -> "Handshake Detour"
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
                    if (source == GeneratorLogPolicy.Filter.HANDSHAKE) {
                        Text(getString(R.string.hd3_session), style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 12.dp))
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
                if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
                    title = { Text(getString(R.string.clear_logcat)) },
                    confirmButton = { TextButton(onClick = { confirmClear = false; clearLogs() }) { Text(getString(android.R.string.ok)) } },
                    dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(getString(android.R.string.cancel)) } })
            }
        }
        reloadSession()
    }

    private fun handshakeLabel(event: String): String = getString(when (event.substringAfter("stage=").substringBefore(' ')) {
        "WARP_CONNECT" -> R.string.hd3_stage_warp_connect
        "WG_HANDSHAKE" -> R.string.hd3_stage_wg_handshake
        "WG_AUTHENTICATED" -> R.string.hd3_stage_wg_authenticated
        "DIRECT_PROBE" -> R.string.hd3_stage_direct_probe
        "SESSION_CONFIRMED" -> R.string.hd3_stage_session_confirmed
        "HELPER_SOCKET_RELEASED" -> R.string.hd3_stage_helper_socket_released
        "DIRECT_ACTIVE" -> R.string.hd3_stage_direct_active
        "MASQUE_TEARDOWN" -> R.string.hd3_stage_masque_teardown
        "FAILED" -> R.string.hd3_stage_failed
        "TIMEOUT" -> R.string.hd3_stage_timeout
        "CANCELLED" -> R.string.hd3_stage_cancelled
        "REKEY" -> R.string.hd3_stage_rekey
        "NETWORK_CHANGED" -> R.string.hd3_stage_network_changed
        "CLOSED" -> R.string.hd3_stage_closed
        else -> R.string.hd3_mode
    })

    private fun reloadSession() = viewLifecycleOwner.lifecycleScope.launch {
        busy.value = true
        try {
            logs.value = withContext(Dispatchers.IO) {
                val counts = SubscriptionSnapshot(app.cacheDir).read()
                val summary = counts?.let { "Last committed subscription: " + it.summary() + "\n" }.orEmpty()
                val observed = com.niefigger.hub.generator.warp.MasqueTrace.lastGeneratorCheck
                    ?.let { "Last generator check · $it\n" }.orEmpty()
                val history = String(SendLog.getHubLog(50 * 1024))
                summary + observed + history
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
                com.niefigger.hub.generator.warp.MasqueTrace.lastGeneratorCheck = null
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
