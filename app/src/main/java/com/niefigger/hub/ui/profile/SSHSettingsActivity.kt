package com.niefigger.hub.ui.profile

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import com.niefigger.hub.R
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.fmt.ssh.SSHBean

class SSHSettingsActivity : ProfileSettingsActivity<SSHBean>() {

    private val extra = com.niefigger.hub.ui.preferences.PreferenceBindingManager()
    private val privateKeyPath = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "privateKeyPath"))
    private val outboundDialer = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "outboundDialer"))
    private val hostKeyAlgorithms = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "hostKeyAlgorithms"))
    private val clientVersion = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "clientVersion"))
    private val cipherAlgorithms = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "cipherAlgorithms"))
    private val macAlgorithms = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "macAlgorithms"))
    private val kexAlgorithms = extra.add(com.niefigger.hub.ui.preferences.PreferenceBinding(com.niefigger.hub.ui.preferences.Type.Text, "kexAlgorithms"))
    override fun createEntity() = SSHBean()

    override fun SSHBean.init() {
        extra.writeToCacheAll(this)
        DataStore.profileName = name
        DataStore.serverAddress = serverAddress
        DataStore.serverPort = serverPort
        DataStore.serverUsername = username
        DataStore.serverAuthType = authType
        DataStore.serverPassword = password
        DataStore.serverPrivateKey = privateKey
        DataStore.serverPassword1 = privateKeyPassphrase
        DataStore.serverCertificates = publicKey
    }

    override fun SSHBean.serialize() {
        extra.fromCacheAll(this)
        name = DataStore.profileName
        serverAddress = DataStore.serverAddress
        serverPort = DataStore.serverPort
        username = DataStore.serverUsername
        authType = DataStore.serverAuthType
        when (authType) {
            SSHBean.AUTH_TYPE_NONE -> {
            }
            SSHBean.AUTH_TYPE_PASSWORD -> {
                password = DataStore.serverPassword
            }
            SSHBean.AUTH_TYPE_PRIVATE_KEY -> {
                privateKey = DataStore.serverPrivateKey
                privateKeyPassphrase = DataStore.serverPassword1
            }
        }
        publicKey = DataStore.serverCertificates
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
        this@SSHSettingsActivity.onCreateOptionsMenu(menu)
        val actions = (0 until menu.size()).map { menu.getItem(it) }
            .filter { it.isVisible && it.itemId != R.id.action_apply }
            .map { item -> item.title.toString() to { this@SSHSettingsActivity.onOptionsItemSelected(item); Unit } }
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
                com.niefigger.hub.ui.compose.SshProfileScreen(
                    onSave = { com.niefigger.hub.util.coroutines.runOnDefaultDispatcher { saveAndExit() } },
                    onClose = { this@SSHSettingsActivity.onBackPressedDispatcher.onBackPressed() },
                    menuItems = actions
                )
            }
        }
    }
}
