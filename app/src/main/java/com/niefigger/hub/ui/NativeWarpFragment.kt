package com.niefigger.hub.ui

import com.niefigger.hub.util.documents.ExportDocumentException
import androidx.compose.ui.res.stringResource

import com.niefigger.hub.ui.generator.common.copyGeneratedConfiguration
import com.niefigger.hub.ui.generator.common.shareGeneratedConfiguration
import com.niefigger.hub.util.documents.writeGeneratedConfiguration
import com.niefigger.hub.data.profile.importGeneratedWireGuard
import com.niefigger.hub.data.profile.importGeneratedMasque
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.core.view.GravityCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import com.niefigger.hub.R
import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.ui.generator.warp.AndroidWarpViewModel
import com.niefigger.hub.ui.generator.warp.WarpDpiSettingsDialog
import com.niefigger.hub.ui.generator.warp.WarpScreen
import com.niefigger.hub.ui.generator.warp.WarpViewModel
import com.niefigger.hub.ui.compose.ProfileEditorTheme
import com.niefigger.hub.ui.compose.HubTopAppBar
import com.niefigger.hub.ui.compose.GeneratorToolsAction
import com.niefigger.hub.util.documents.CreateExportDocument
import com.niefigger.hub.util.documents.ensureExportExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

open class NativeWarpFragment : ToolbarFragment() {
    private val model by lazy { ViewModelProvider(requireActivity())[AndroidWarpViewModel::class.java] }
    class FileState : ViewModel() {
        internal var pendingOutput: WarpConfExporter.Output? = null
        internal var saving = false
        override fun onCleared() { pendingOutput = null; saving = false; super.onCleared() }
    }
    private val files by lazy { ViewModelProvider(this)[FileState::class.java] }
    private val save = registerForActivityResult(CreateExportDocument()) { uri ->
        val output = files.pendingOutput
        files.pendingOutput = null
        if (uri != null && output != null) {
            val context = requireContext()
            val resolver = context.contentResolver
            files.saving = true
            lifecycleScope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val destination = resolver.ensureExportExtension(uri, output.fileName)
                            resolver.writeGeneratedConfiguration(destination, output.text)
                        }
                    }
                    val message = when {
                        result.isSuccess -> R.string.ui_configuration_saved
                        else -> (result.exceptionOrNull() as? ExportDocumentException)?.messageRes
                            ?: R.string.ui_unable_to_save_configuration
                    }
                    Toast.makeText(context, context.getString(message),
                        Toast.LENGTH_SHORT).show()
                } finally {
                    files.saving = false
                }
            }
        }
    }

    private fun saveOutput(output: WarpConfExporter.Output) {
        if (files.saving || files.pendingOutput != null) return
        files.pendingOutput = output
        try {
            save.launch(output.fileName)
        } catch (_: Exception) {
            files.pendingOutput = null
            Toast.makeText(requireContext(), requireContext().getString(R.string.ui_unable_to_open_save_dialog), Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                ProfileEditorTheme {
                    val warp = model.model
                    val state by warp.state.collectAsState()
                    val keyboardVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
                    Column(Modifier.fillMaxSize()) {
                        HubTopAppBar(title = getString(R.string.menu_warp), onNavigation = {
                            (requireActivity() as MainActivity).binding.drawerLayout.openDrawer(GravityCompat.START)
                        }) {
                            GeneratorToolsAction {
                                (requireActivity() as MainActivity).openGeneratorTools(R.id.nav_warp)
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            WarpScreen(warp, onCopy = { requireContext().copyGeneratedConfiguration(it) },
                                onSave = ::saveOutput, onImport = ::importConfig,
                                onShare = { requireContext().shareGeneratedConfiguration(it) },
                                externalEditActions = true,
                                onOpenLogs = { (requireActivity() as MainActivity).openGeneratorLogs(R.id.nav_warp) })
                        }
                        if (!keyboardVisible && state.canShowEditActions) WarpEditActionBar(warp, state)
                    }
                }
            }
        }

    private fun importConfig(text: String) {
        val context = requireContext().applicationContext
        val name = model.model.state.value.output?.fileName?.substringBeforeLast('.') ?: "WARP"
        lifecycleScope.launch {
            val count = if (model.model.state.value.protocol == WarpViewModel.Protocol.MASQUE)
                importGeneratedMasque(text) else importGeneratedWireGuard(name, text)
            Toast.makeText(context, if (count > 0) context.getString(R.string.warpgen_imported, count)
                else requireContext().getString(R.string.ui_unable_to_import_configuration), Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun WarpEditActionBar(model: WarpViewModel, state: WarpViewModel.State) {
    val focusManager = LocalFocusManager.current
    Surface(Modifier.fillMaxWidth(), tonalElevation = 3.dp) {
        Column {
            HorizontalDivider()
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)
                        .heightIn(max = 80.dp).verticalScroll(rememberScrollState()))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedIconButton(
                    onClick = {
                        focusManager.clearFocus()
                        model.requestResetAccount()
                    },
                    enabled = !state.busy,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.ui_reset_account),
                        tint = if (state.busy) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        else MaterialTheme.colorScheme.error)
                }
                if (state.busy) {
                    OutlinedButton(onClick = model::cancel,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.ui_cancel))
                    }
                } else {
                    Button(onClick = {
                        focusManager.clearFocus()
                        model.generate()
                    }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.ui_apply_configuration))
                    }
                }
            }
        }
    }
}
