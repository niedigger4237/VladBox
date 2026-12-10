package com.niefigger.hub.ui.profile

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import com.niefigger.hub.R
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.util.serialization.applyDefaultValues

class HysteriaSettingsActivity : ProfileSettingsActivity<HysteriaBean>() {

    private val extra = com.niefigger.hub.ui.preferences.PreferenceBindingManager()
    private val hy2ObfsType = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2ObfsType"))
    private val hy2BbrProfile = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2BbrProfile"))
    private val hy2HopIntervalMax = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2HopIntervalMax"))
    private val hy2GeckoMin = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2GeckoMin"))
    private val hy2GeckoMax = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2GeckoMax"))

    private val hy2Network = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2Network"))
    private val hy2IdleTimeout = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2IdleTimeout"))
    private val hy2KeepAlive = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2KeepAlive"))
    private val hy2StreamWindow = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2StreamWindow"))
    private val hy2ConnectionWindow = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2ConnectionWindow"))
    private val hy2MaxStreams = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2MaxStreams"))
    private val hy2InitialPacket = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2InitialPacket"))
    private val hy2Realm = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hy2Realm"))
    private val hy2BrutalDebug = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Bool, "hy2BrutalDebug"))
    private val hy2DisableChrome = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Bool, "hy2DisableChrome"))
    private val hy2DisablePathMtu = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Bool, "hy2DisablePathMtu"))

    override fun createEntity() = HysteriaBean().applyDefaultValues()

    override fun HysteriaBean.init() {
        extra.writeToCacheAll(this)
        DataStore.profileCacheStore.putString("outboundDialer", outboundDialer)
        DataStore.profileCacheStore.putString("quicTlsOptions", quicTlsOptions)
        DataStore.profileName = name
        DataStore.protocolVersion = protocolVersion
        DataStore.serverAddress = serverAddress
        DataStore.serverPorts = serverPorts
        DataStore.serverObfs = obfuscation
        DataStore.serverAuthType = authPayloadType
        DataStore.serverProtocolInt = protocol
        DataStore.serverPassword = authPayload
        DataStore.serverSNI = sni
        DataStore.serverALPN = alpn
        DataStore.serverCertificates = caText
        DataStore.serverAllowInsecure = allowInsecure
        DataStore.serverUploadSpeed = uploadMbps
        DataStore.serverDownloadSpeed = downloadMbps
        DataStore.serverStreamReceiveWindow = streamReceiveWindow
        DataStore.serverConnectionReceiveWindow = connectionReceiveWindow
        DataStore.serverDisableMtuDiscovery = disableMtuDiscovery
        DataStore.serverHopInterval = hopInterval
    }

    override fun HysteriaBean.serialize() {
        extra.fromCacheAll(this)
        outboundDialer = DataStore.profileCacheStore.getString("outboundDialer", "").orEmpty()
        quicTlsOptions = DataStore.profileCacheStore.getString("quicTlsOptions", "").orEmpty()
        name = DataStore.profileName
        protocolVersion = DataStore.protocolVersion
        serverAddress = DataStore.serverAddress
        serverPorts = DataStore.serverPorts
        obfuscation = DataStore.serverObfs
        authPayloadType = DataStore.serverAuthType
        authPayload = DataStore.serverPassword
        protocol = DataStore.serverProtocolInt
        sni = DataStore.serverSNI
        alpn = DataStore.serverALPN
        caText = DataStore.serverCertificates
        allowInsecure = DataStore.serverAllowInsecure
        uploadMbps = DataStore.serverUploadSpeed
        downloadMbps = DataStore.serverDownloadSpeed
        streamReceiveWindow = DataStore.serverStreamReceiveWindow
        connectionReceiveWindow = DataStore.serverConnectionReceiveWindow
        disableMtuDiscovery = DataStore.serverDisableMtuDiscovery
        hopInterval = DataStore.serverHopInterval
    }

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
    }

    override fun PreferenceFragmentCompat.viewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        val legacyList = listView
        val parent = legacyList.parent as? android.view.ViewGroup ?: return
        val index = parent.indexOfChild(legacyList)
        val params = legacyList.layoutParams
        val menu = androidx.appcompat.widget.PopupMenu(requireContext(), legacyList).menu
        this@HysteriaSettingsActivity.onCreateOptionsMenu(menu)
        val actions = (0 until menu.size()).map { menu.getItem(it) }
            .filter { it.isVisible && it.itemId != R.id.action_apply }
            .map { item -> item.title.toString() to { this@HysteriaSettingsActivity.onOptionsItemSelected(item); Unit } }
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
                com.niefigger.hub.ui.compose.QuicProfileScreen(
                    tuic = false,
                    onSave = { com.niefigger.hub.util.coroutines.runOnDefaultDispatcher { saveAndExit() } },
                    onClose = { this@HysteriaSettingsActivity.onBackPressedDispatcher.onBackPressed() },
                    menuItems = actions
                )
            }
        }
    }
}
