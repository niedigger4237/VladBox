package com.niefigger.hub.ui.profile

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.R
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.ui.preferences.PreferenceBinding
import com.niefigger.hub.ui.preferences.PreferenceBindingManager
import com.niefigger.hub.ui.preferences.Type

class WireGuardSettingsActivity : ProfileSettingsActivity<WireGuardBean>() {

    override fun createEntity() = WireGuardBean()


    override fun PreferenceFragmentCompat.viewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        val legacyList = listView
        val parent = legacyList.parent as? android.view.ViewGroup ?: return
        val index = parent.indexOfChild(legacyList)
        val params = legacyList.layoutParams
        val menu = androidx.appcompat.widget.PopupMenu(requireContext(), legacyList).menu
        this@WireGuardSettingsActivity.onCreateOptionsMenu(menu)
        val actions = (0 until menu.size()).map { menu.getItem(it) }
            .filter { it.isVisible && it.itemId != R.id.action_apply }
            .map { item -> item.title.toString() to { this@WireGuardSettingsActivity.onOptionsItemSelected(item); Unit } }
        supportActionBar?.hide()
        findViewById<android.view.View>(R.id.appbar)?.visibility = android.view.View.GONE
        findViewById<android.view.View>(R.id.settings)?.let { container ->
            container.layoutParams = container.layoutParams.apply { height = android.view.ViewGroup.LayoutParams.MATCH_PARENT }
        }
        parent.removeView(legacyList)
        val host = androidx.compose.ui.platform.ComposeView(requireContext())
        host.setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        parent.addView(host, index, params)
        host.setContent {
            com.niefigger.hub.ui.compose.HubTheme {
                com.niefigger.hub.ui.compose.WireGuardProfileScreen(
                    bindings = editorBindings,
                    onImport = {
                        com.google.android.material.dialog.MaterialAlertDialogBuilder(this@WireGuardSettingsActivity)
                            .setMessage(R.string.wg_replace_settings)
                            .setPositiveButton(R.string.backup_import) { _, _ -> launchImport() }
                            .setNegativeButton(android.R.string.cancel, null).show()
                    },
                    onExport = {
                        com.google.android.material.dialog.MaterialAlertDialogBuilder(this@WireGuardSettingsActivity)
                            .setMessage(R.string.wg_private_export_warning)
                            .setPositiveButton(R.string.action_export) { _, _ -> launchExport() }
                            .setNegativeButton(android.R.string.cancel, null).show()
                    },
                    onClose = { this@WireGuardSettingsActivity.onBackPressedDispatcher.onBackPressed() },
                    menuItems = actions,
                    onSave = {
                        com.niefigger.hub.util.coroutines.runOnDefaultDispatcher { saveAndExit() }
                    }
                )
            }
        }
    }

    private val editorBindings = WireGuardEditorBindings(
        ownsCache = ::ownsEditorCache,
        canEdit = ::canEditDraft,
        readText = { DataStore.profileCacheStore.getString(it, "") ?: "" },
        readFlag = { DataStore.profileCacheStore.getBoolean(it, false) },
        writeText = { key, value -> DataStore.profileCacheStore.putString(key, value) },
        writeFlag = { key, value -> DataStore.profileCacheStore.putBoolean(key, value) },
    )

    private var importDialog: androidx.appcompat.app.AlertDialog? = null

    private fun launchImport() {
        if (!canEditDraft()) return
        val request = wireGuardFileState.beginImport() ?: return
        try {
            importConf.launch(arrayOf("*/*"))
        } catch (e: Exception) {
            wireGuardFileState.consume(request)
            fileError(R.string.wg_import_failed, e)
        }
    }

    private fun launchExport() {
        if (!canEditDraft() || wireGuardFileState.pending != null) return
        try {
            val bean = createEntity().apply { initializeDefaultValues(); pbm.fromCacheAll(this) }
            val awg = DataStore.profileCacheStore.getBoolean("awgEnabled", false)
            if (!awg) bean.clearAmnezia()
            val proton = com.niefigger.hub.fmt.wireguard.isProtonStreamTransport(bean.wgTransport)
            val text = if (proton) com.niefigger.hub.fmt.wireguard.ProtonTcpJson.export(bean)
                else com.niefigger.hub.fmt.wireguard.WireGuardConf.export(bean)
            val request = wireGuardFileState.beginExport(if (bean.wgTransport == "proton_stealth") "proton-stealth.json" else if (proton) "proton-tcp.json" else if (awg) "amneziawg.conf" else "wireguard.conf", text) ?: return
            try {
                exportConf.launch(request.fileName)
            } catch (e: Exception) {
                wireGuardFileState.consume(request)
                throw e
            }
        } catch (e: Exception) {
            fileError(R.string.wg_export_failed, e)
        }
    }

    private fun fileError(@androidx.annotation.StringRes operation: Int, e: Exception) {
        // Parser and document-provider exceptions can contain configuration data.
        val detail = when (e) {
            is java.io.IOException, is SecurityException ->
                if (operation == R.string.wg_import_failed) R.string.file_read_failed else R.string.file_write_failed
            else -> when (e.message) {
                "At least one peer is required" -> R.string.wg_peer_required
                "Conflicting WireGuard Reserved values" -> R.string.wg_reserved_conflict
                "Required WireGuard fields are missing" -> R.string.wg_required_fields_missing
                else -> R.string.wg_invalid_config
            }
        }
        android.widget.Toast.makeText(this, getString(operation, getString(detail)), android.widget.Toast.LENGTH_LONG).show()
    }

    private fun warningMessage(warning: String): String = when {
        warning == "DNS from file was not applied; global DNS is unchanged." -> getString(R.string.wg_dns_ignored)
        warning == "Reserved ignored: it is not an AmneziaWG parameter." -> getString(R.string.wg_reserved_ignored)
        else -> {
            val option = warning.removePrefix("Ignored unsupported option: ")
            if (option != warning && option.matches(Regex("[a-z0-9_-]{1,48}"))) {
                getString(R.string.wg_option_ignored, option)
            } else getString(R.string.wg_unknown_option_ignored)
        }
    }

    private fun showPendingImport() {
        if (!canEditDraft() || importDialog?.isShowing == true || supportFragmentManager.isStateSaved) return
        val request = wireGuardFileState.pending as? WireGuardFileEditState.ImportPreview ?: return
        val bean = request.bean
        val protocol = if (bean.wgTransport == "proton_stealth") "Proton Stealth" else if (bean.wgTransport == "proton_tcp") "Proton TCP" else if (bean.isAmnezia) "AmneziaWG" else "WireGuard"
        importDialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.wg_detected_protocol, protocol))
            .setMessage((listOf(getString(R.string.wg_replace_settings)) + request.warnings.map(::warningMessage)).joinToString("\n\n"))
            .setPositiveButton(R.string.backup_import) { _, _ ->
                if (canEditDraft() && wireGuardFileState.consume(request)) {
                    try {
                        pbm.writeToCacheAll(bean)
                        DataStore.profileCacheStore.putBoolean("awgEnabled", bean.isAmnezia)
                        supportFragmentManager.beginTransaction().replace(R.id.settings, ProfileSettingsActivity.MyPreferenceFragmentCompat()).commitNow()
                        DataStore.dirty = true
                    } catch (e: Exception) {
                        fileError(R.string.wg_import_failed, e)
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> wireGuardFileState.consume(request) }
            .setOnCancelListener { wireGuardFileState.consume(request) }
            .show()
    }

    override fun onPostResume() {
        super.onPostResume()
        showPendingImport()
    }

    override fun onDestroy() {
        importDialog?.dismiss()
        importDialog = null
        super.onDestroy()
    }

    private val importConf = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val request = wireGuardFileState.pending as? WireGuardFileEditState.ImportPicker ?: return@registerForActivityResult
        if (uri == null || !canEditDraft()) {
            wireGuardFileState.consume(request)
            return@registerForActivityResult
        }
        try {
            val text = contentResolver.openInputStream(uri)?.use { com.niefigger.hub.fmt.importing.ProfileFile.read(it) } ?: throw java.io.IOException("Cannot read file")
            val result = if (text.trimStart().removePrefix("\uFEFF").trimStart().startsWith("{")) {
                val node = org.json.JSONObject(text.trimStart().removePrefix("\uFEFF"))
                com.niefigger.hub.fmt.wireguard.WireGuardConf.ImportResult(
                    com.niefigger.hub.fmt.wireguard.ProtonTcpJson.parse(node, com.niefigger.hub.fmt.ProfileJsonNames.importedName(node)), emptyList())
            } else com.niefigger.hub.fmt.wireguard.WireGuardConf.parseWithWarnings(text)
            val bean = result.bean
            val current = createEntity().apply { initializeDefaultValues(); pbm.fromCacheAll(this) }
            if (bean.name.isBlank()) bean.name = current.name
            wireGuardFileState.preview(request, bean, result.warnings)
            showPendingImport()
        } catch (e: Exception) {
            wireGuardFileState.consume(request)
            fileError(R.string.wg_import_failed, e)
        }
    }
    private val exportConf = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val request = wireGuardFileState.pending as? WireGuardFileEditState.Export ?: return@registerForActivityResult
        if (!wireGuardFileState.consume(request) || uri == null || !canEditDraft()) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(request.text) } ?: throw java.io.IOException("Cannot write file")
        } catch (e: Exception) {
            fileError(R.string.wg_export_failed, e)
        }
    }

    private val pbm = PreferenceBindingManager()
    private val name = pbm.add(PreferenceBinding(Type.Text, "name"))
    private val serverAddress = pbm.add(PreferenceBinding(Type.Text, "serverAddress"))
    private val serverPort = pbm.add(PreferenceBinding(Type.TextToInt, "serverPort"))
    private val localAddress = pbm.add(PreferenceBinding(Type.Text, "localAddress"))
    private val privateKey = pbm.add(PreferenceBinding(Type.Text, "privateKey"))
    private val peerPublicKey = pbm.add(PreferenceBinding(Type.Text, "peerPublicKey"))
    private val peerPreSharedKey = pbm.add(PreferenceBinding(Type.Text, "peerPreSharedKey"))
    private val mtu = pbm.add(PreferenceBinding(Type.TextToInt, "mtu"))
    private val reserved = pbm.add(PreferenceBinding(Type.Text, "reserved"))
    private val persistentKeepalive = pbm.add(PreferenceBinding(Type.TextToInt, "persistentKeepalive"))
    private val system = pbm.add(PreferenceBinding(Type.Bool, "system"))
    private val workers = pbm.add(PreferenceBinding(Type.TextToInt, "workers"))
    private val udpTimeout = pbm.add(PreferenceBinding(Type.Text, "udpTimeout"))
    private val wgInterfaceName = pbm.add(PreferenceBinding(Type.Text, "wgInterfaceName"))
    private val wgListenPort = pbm.add(PreferenceBinding(Type.TextToInt, "wgListenPort"))
    private val wgUdpMapping = pbm.add(PreferenceBinding(Type.Text, "wgUdpMapping"))
    private val wgUdpFiltering = pbm.add(PreferenceBinding(Type.Text, "wgUdpFiltering"))
    private val wgUdpNatMax = pbm.add(PreferenceBinding(Type.TextToInt, "wgUdpNatMax"))
    private val wgBuffers = pbm.add(PreferenceBinding(Type.TextToInt, "wgBuffers"))
    private val wgDisablePauses = pbm.add(PreferenceBinding(Type.Bool, "wgDisablePauses"))
    private val wgAllowedIps = pbm.add(PreferenceBinding(Type.Text, "wgAllowedIps"))
    private val wgDialer = pbm.add(PreferenceBinding(Type.Text, "wgDialer"))
    private val wgTransport = pbm.add(PreferenceBinding(Type.Text, "wgTransport"))
    private val wgStealthServerName = pbm.add(PreferenceBinding(Type.Text, "wgStealthServerName"))
    private val wgStealthRecordFragment = pbm.add(PreferenceBinding(Type.Bool, "wgStealthRecordFragment"))
    private val wgStealthPadding = pbm.add(PreferenceBinding(Type.TextToInt, "wgStealthPadding"))
    private val wgStealthFragment = pbm.add(PreferenceBinding(Type.Bool, "wgStealthFragment"))
    private val wgStealthFingerprint = pbm.add(PreferenceBinding(Type.Text, "wgStealthFingerprint"))
    private val wgStealthTimeout = pbm.add(PreferenceBinding(Type.TextToInt, "wgStealthTimeout"))
    private val wgExtraPeers = pbm.add(PreferenceBinding(Type.Text, "wgExtraPeers"))
    private val awgJc = pbm.add(PreferenceBinding(Type.TextToInt, "awgJc"))
    private val awgJmin = pbm.add(PreferenceBinding(Type.TextToInt, "awgJmin"))
    private val awgJmax = pbm.add(PreferenceBinding(Type.TextToInt, "awgJmax"))
    private val awgS1 = pbm.add(PreferenceBinding(Type.TextToInt, "awgS1"))
    private val awgS2 = pbm.add(PreferenceBinding(Type.TextToInt, "awgS2"))
    private val awgS3 = pbm.add(PreferenceBinding(Type.TextToInt, "awgS3"))
    private val awgS4 = pbm.add(PreferenceBinding(Type.TextToInt, "awgS4"))
    private val awgH1 = pbm.add(PreferenceBinding(Type.Text, "awgH1"))
    private val awgH2 = pbm.add(PreferenceBinding(Type.Text, "awgH2"))
    private val awgH3 = pbm.add(PreferenceBinding(Type.Text, "awgH3"))
    private val awgH4 = pbm.add(PreferenceBinding(Type.Text, "awgH4"))
    private val awgIp = pbm.add(PreferenceBinding(Type.Text, "awgIp"))
    private val awgId = pbm.add(PreferenceBinding(Type.Text, "awgId"))
    private val awgIb = pbm.add(PreferenceBinding(Type.Text, "awgIb"))
    private val awgI1 = pbm.add(PreferenceBinding(Type.Text, "awgI1"))
    private val awgI2 = pbm.add(PreferenceBinding(Type.Text, "awgI2"))
    private val awgI3 = pbm.add(PreferenceBinding(Type.Text, "awgI3"))
    private val awgI4 = pbm.add(PreferenceBinding(Type.Text, "awgI4"))
    private val awgI5 = pbm.add(PreferenceBinding(Type.Text, "awgI5"))
    private val awgHpk = pbm.add(PreferenceBinding(Type.Text, "awgHpk"))
    private val awgCpa = pbm.add(PreferenceBinding(Type.Text, "awgCpa"))
    private val awgRekeyAfter = pbm.add(PreferenceBinding(Type.Text, "awgRekeyAfter"))
    private val awgRekeyTimeout = pbm.add(PreferenceBinding(Type.Text, "awgRekeyTimeout"))
    private val awgRejectAfter = pbm.add(PreferenceBinding(Type.Text, "awgRejectAfter"))
    private val awgKeepaliveTimeout = pbm.add(PreferenceBinding(Type.Text, "awgKeepaliveTimeout"))
    private val awgMaxHandshake = pbm.add(PreferenceBinding(Type.Text, "awgMaxHandshake"))
    private val awgRandomTrailers = pbm.add(PreferenceBinding(Type.Bool, "awgRandomTrailers"))
    private val awgDisableCookies = pbm.add(PreferenceBinding(Type.Bool, "awgDisableCookies"))

    override fun WireGuardBean.init() {
        pbm.writeToCacheAll(this)
        DataStore.profileCacheStore.putBoolean("awgEnabled", isAmnezia)
    }

    override fun WireGuardBean.serialize() {
        pbm.fromCacheAll(this)
        // переключатель AmneziaWG выключен — профиль становится обычным WireGuard
        if (!DataStore.profileCacheStore.getBoolean("awgEnabled", false)) clearAmnezia()
        else {
            reserved = ""
            com.niefigger.hub.fmt.wireguard.AwgValidation.requireValid(this)
        }
        com.niefigger.hub.fmt.wireguard.requireValidWireGuardTransport(this)
    }

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
    }
}
