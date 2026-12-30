package com.niefigger.hub.ui

import com.niefigger.hub.util.documents.ExportDocumentException
import com.niefigger.hub.ui.generator.common.copyGeneratedConfiguration
import com.niefigger.hub.ui.generator.common.shareGeneratedConfiguration
import com.niefigger.hub.util.documents.writeGeneratedConfiguration
import com.niefigger.hub.data.profile.importGeneratedWireGuard
import com.niefigger.hub.config.wireguard.proton.HandshakeIssue
import com.niefigger.hub.data.profile.importGeneratedProtonEndpoint
import android.content.Context
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.core.view.GravityCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.niefigger.hub.ui.generator.proton.ProtonSessionViewModel
import androidx.lifecycle.lifecycleScope
import com.niefigger.hub.R
import com.niefigger.hub.config.wireguard.ProtonConfExporter as Conf
import com.niefigger.hub.ui.generator.proton.ProtonEditActions
import com.niefigger.hub.config.wireguard.proton.ProtonImport
import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.generator.proton.ProtonPresets
import com.niefigger.hub.ui.generator.proton.ProtonScreen
import com.niefigger.hub.ui.generator.proton.ProtonScreenState
import com.niefigger.hub.ui.compose.ProfileEditorTheme
import com.niefigger.hub.ui.compose.HubTopAppBar
import com.niefigger.hub.ui.compose.GeneratorToolsAction
import com.niefigger.hub.util.documents.CreateExportDocument
import com.niefigger.hub.util.documents.ensureExportExtension
import com.niefigger.hub.util.documents.exportMimeType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

open class NativeProtonFragment : ToolbarFragment() {
    class FileState : ViewModel() {
        internal var proton: ProtonScreenState? = null
        internal var pending: List<Conf.Output> = emptyList()
        internal var importing = false
        internal var pendingImportRevision: Long? = null
        internal var saving = false

        override fun onCleared() {
            pendingImportRevision?.let { proton?.finishImport(it) }
            proton = null
            pending = emptyList()
            pendingImportRevision = null
            super.onCleared()
        }
    }

    private val model by lazy { ViewModelProvider(this)[FileState::class.java] }
    private val session by lazy { ViewModelProvider(requireActivity())[ProtonSessionViewModel::class.java] }
    private val presets get() = session.presets
    private val proton get() = session.state.also { model.proton = it }

    private fun notify(context: Context, message: String) =
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    private fun pickSources(catalogMode: Boolean = false) {
        if (model.importing || model.pendingImportRevision != null) {
            notify(requireContext(), requireContext().getString(R.string.ui_previous_file_operation_is_still_finishing))
            return
        }
        val revision = proton.beginImport(catalogMode) ?: return
        model.pendingImportRevision = revision
        try {
            pick.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            model.pendingImportRevision = null
            proton.finishImport(revision)
            notify(requireContext(), requireContext().getString(R.string.ui_unable_to_open_file_picker))
        }
    }

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val revision = model.pendingImportRevision
        model.pendingImportRevision = null
        if (revision != null) {
            val state = proton
            if (uris.isEmpty() || !state.isImportCurrent(revision) || model.importing) {
                state.finishImport(revision)
            } else {
                val context = requireContext().applicationContext
                val resolver = context.contentResolver
                model.importing = true
                lifecycleScope.launch {
                    try {
                        if (state.isCatalogImport(revision)) {
                            try {
                                require(uris.size == 1)
                                val records = state.readImport(revision) {
                                    withContext(Dispatchers.IO) {
                                        val text = requireNotNull(resolver.openInputStream(uris.single())).use { ProtonImport.readCatalog(it) }
                                        com.niefigger.hub.config.wireguard.proton.ProtonEndpointCatalog.parse(text).also { require(it.isNotEmpty()) }
                                    }
                                } ?: return@launch
                                if (state.publishCatalog(revision, records)) {
                                    notify(context, getString(R.string.generator_proton_catalog_count, records.size))
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) {
                                if (state.isCatalogImport(revision)) notify(context, getString(R.string.generator_proton_catalog_invalid))
                            }
                            return@launch
                        }
                        val loaded = state.readImport(revision) {
                            withContext(Dispatchers.IO) {
                                var remaining = ProtonImport.MAX_BATCH_BYTES
                                uris.take(ProtonImport.MAX_FILES).mapNotNull { uri ->
                                    currentCoroutineContext().ensureActive()
                                    try {
                                        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                                            null, null, null)?.use {
                                            if (it.moveToFirst()) it.getString(0) else null
                                        } ?: "proton.conf"
                                        val text = requireNotNull(resolver.openInputStream(uri)).use {
                                            ProtonImport.read(it, remaining)
                                        }
                                        currentCoroutineContext().ensureActive()
                                        remaining -= ProtonImport.size(text)
                                        ProtonParser.Source(name, text)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        null
                                    }
                                }
                            }
                        } ?: return@launch
                        if (state.publishImport(revision, loaded)) {
                            notify(context, getString(R.string.generator_files_loaded, loaded.size, uris.size - loaded.size))
                        }
                    } finally {
                        model.importing = false
                        state.finishImport(revision)
                    }
                }
            }
        }
    }

    private val save = registerForActivityResult(CreateExportDocument()) { uri ->
        val output = model.pending.singleOrNull()
        model.pending = emptyList()
        if (uri != null && output != null) {
            val context = requireContext().applicationContext
            val resolver = context.contentResolver
            model.saving = true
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
                    notify(context, getString(message))
                } finally {
                    model.saving = false
                }
            }
        }
    }

    private val folder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val outputs = model.pending
        model.pending = emptyList()
        if (uri != null && outputs.isNotEmpty()) {
            val context = requireContext().applicationContext
            val resolver = context.contentResolver
            model.saving = true
            lifecycleScope.launch {
                try {
                    val count = withContext(Dispatchers.IO) {
                        val dir = DocumentFile.fromTreeUri(context, uri) ?: return@withContext 0
                        val existing = dir.listFiles().mapNotNull { it.name?.lowercase(Locale.ROOT) }.toMutableSet()
                        outputs.count { output ->
                            currentCoroutineContext().ensureActive()
                            val name = output.fileName.lowercase(Locale.ROOT)
                            if (name in existing) return@count false
                            runCatching {
                                val file = requireNotNull(dir.createFile(exportMimeType(output.fileName), output.fileName))
                                var destination = file.uri
                                try {
                                    destination = resolver.ensureExportExtension(destination, output.fileName)
                                    resolver.writeGeneratedConfiguration(destination, output.text)
                                    existing += name
                                } catch (e: Exception) {
                                    runCatching { DocumentsContract.deleteDocument(resolver, destination) }
                                    throw e
                                }
                            }.isSuccess
                        }
                    }
                    notify(context, getString(R.string.generator_files_saved, count, outputs.size))
                } finally {
                    model.saving = false
                }
            }
        }
    }

    private fun saveOutputs(outputs: List<Conf.Output>) {
        if (outputs.isEmpty() || model.saving || model.pending.isNotEmpty()) return
        model.pending = outputs
        try {
            if (outputs.size == 1) save.launch(outputs.single().fileName) else folder.launch(null)
        } catch (_: Exception) {
            model.pending = emptyList()
            notify(requireContext(), requireContext().getString(R.string.ui_unable_to_open_save_dialog))
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                ProfileEditorTheme {
                    val scope = session.viewModelScope
                    val keyboardVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
                    Column(Modifier.fillMaxSize()) {
                        HubTopAppBar(title = getString(R.string.menu_proton), onNavigation = {
                            (requireActivity() as MainActivity).binding.drawerLayout.openDrawer(GravityCompat.START)
                        }) {
                            GeneratorToolsAction {
                                (requireActivity() as MainActivity).openGeneratorTools(R.id.nav_proton)
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            ProtonScreen(
                                presets, proton, onPick = { pickSources() }, onPickCatalog = { pickSources(true) },
                                onCopy = { requireContext().copyGeneratedConfiguration(it) },
                                onSave = ::saveOutputs, onImport = ::importConfig,
                                onShare = { requireContext().shareGeneratedConfiguration(it) },
                                externalEditActions = true, scope = scope,
                                onOpenLogs = { (requireActivity() as MainActivity).openGeneratorLogs(R.id.nav_proton) }
                            )
                        }
                        if (!keyboardVisible && proton.isEditing) {
                            Surface(Modifier.fillMaxWidth(), tonalElevation = 3.dp) {
                                Column {
                                    HorizontalDivider()
                                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                        ProtonEditActions(proton, horizontal = true, scope = scope)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    private fun importConfig(text: String) {
        val context = requireContext().applicationContext
        val name = text.lineSequence().firstOrNull()?.removePrefix("#")?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "Proton"
        lifecycleScope.launch {
            val count = try {
                if (text.trimStart().startsWith("{")) importGeneratedProtonEndpoint(text)
                else importGeneratedWireGuard(name, text)
            } catch (e: HandshakeIssue) {
                if (proton.handshake) {
                    proton.reportImportFailure(e.code)
                    notify(context, context.getString(HandshakeIssue.messageId(e.code)))
                } else notify(context, context.getString(R.string.ui_unable_to_import_configuration))
                return@launch
            }
            notify(context, if (count > 0) context.getString(R.string.warpgen_imported, count)
                else requireContext().getString(R.string.ui_unable_to_import_configuration))
        }
    }
}
