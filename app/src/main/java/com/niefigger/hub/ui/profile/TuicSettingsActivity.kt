package com.niefigger.hub.ui.profile

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import com.niefigger.hub.R
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.fmt.tuic.TuicBean
import com.niefigger.hub.util.serialization.applyDefaultValues

class TuicSettingsActivity : ProfileSettingsActivity<TuicBean>() {

    private val extra = com.niefigger.hub.ui.preferences.PreferenceBindingManager()
    private val tuicHeartbeat = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "tuicHeartbeat"))
    private val tuicNetwork = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "tuicNetwork"))
    private val tuicIdleTimeout = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "tuicIdleTimeout"))
    private val tuicKeepAlive = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "tuicKeepAlive"))
    private val tuicStreamWindow = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "tuicStreamWindow"))
    private val tuicConnectionWindow = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "tuicConnectionWindow"))
    private val tuicMaxStreams = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "tuicMaxStreams"))
    private val tuicInitialPacket = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "tuicInitialPacket"))
    private val tuicUdpOverStream = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Bool, "tuicUdpOverStream"))
    private val tuicDisablePathMtu = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Bool, "tuicDisablePathMtu"))

    override fun createEntity() = TuicBean().applyDefaultValues()

    override fun TuicBean.init() {
        extra.writeToCacheAll(this)
        DataStore.profileCacheStore.putString("outboundDialer", outboundDialer)
        DataStore.profileCacheStore.putString("quicTlsOptions", quicTlsOptions)
        DataStore.profileName = name
        DataStore.serverAddress = serverAddress
        DataStore.serverPort = serverPort
        DataStore.serverUsername = uuid
        DataStore.serverPassword = token
        DataStore.serverALPN = alpn
        DataStore.serverCertificates = caText
        DataStore.serverUDPRelayMode = udpRelayMode
        DataStore.serverCongestionController = congestionController
        DataStore.serverDisableSNI = disableSNI
        DataStore.serverSNI = sni
        DataStore.serverReduceRTT = reduceRTT
        DataStore.serverAllowInsecure = allowInsecure
    }

    override fun TuicBean.serialize() {
        extra.fromCacheAll(this)
        outboundDialer = DataStore.profileCacheStore.getString("outboundDialer", "").orEmpty()
        quicTlsOptions = DataStore.profileCacheStore.getString("quicTlsOptions", "").orEmpty()
        name = DataStore.profileName
        serverAddress = DataStore.serverAddress
        serverPort = DataStore.serverPort
        uuid = DataStore.serverUsername
        token = DataStore.serverPassword
        alpn = DataStore.serverALPN
        caText = DataStore.serverCertificates
        udpRelayMode = DataStore.serverUDPRelayMode
        congestionController = DataStore.serverCongestionController
        disableSNI = DataStore.serverDisableSNI
        sni = DataStore.serverSNI
        reduceRTT = DataStore.serverReduceRTT
        allowInsecure = DataStore.serverAllowInsecure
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
        this@TuicSettingsActivity.onCreateOptionsMenu(menu)
        val actions = (0 until menu.size()).map { menu.getItem(it) }
            .filter { it.isVisible && it.itemId != R.id.action_apply }
            .map { item -> item.title.toString() to { this@TuicSettingsActivity.onOptionsItemSelected(item); Unit } }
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
                    tuic = true,
                    onSave = { com.niefigger.hub.util.coroutines.runOnDefaultDispatcher { saveAndExit() } },
                    onClose = { this@TuicSettingsActivity.onBackPressedDispatcher.onBackPressed() },
                    menuItems = actions
                )
            }
        }
    }
}
