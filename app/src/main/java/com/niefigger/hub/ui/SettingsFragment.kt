package com.niefigger.hub.ui

import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import com.niefigger.hub.ui.compose.SettingsViewModel
import com.niefigger.hub.R
import com.niefigger.hub.ui.layout.ListListener

class SettingsFragment : ToolbarFragment(R.layout.layout_config_settings) {
    companion object {
        private const val GENERATOR_ORIGIN = "hub_generator_tools_origin"

        internal fun forGenerator(origin: Int): SettingsFragment {
            require(origin == R.id.nav_warp || origin == R.id.nav_proton)
            return SettingsFragment().apply {
                arguments = Bundle().apply { putInt(GENERATOR_ORIGIN, origin) }
            }
        }
    }

    // Bound to this destination. A normal drawer visit has no generator return route.
    internal val generatorOrigin: Int?
        get() = arguments?.getInt(GENERATOR_ORIGIN)?.takeIf { it == R.id.nav_warp || it == R.id.nav_proton }

    private val useNativeSettings get() = generatorOrigin != null || !com.niefigger.hub.NieFiggerHub.isTv
    internal val settingsModel by lazy { ViewModelProvider(this)[SettingsViewModel::class.java] }
    internal val canNavigateBack: Boolean get() = useNativeSettings && settingsModel.canNavigateBack
    internal fun navigateBack() { settingsModel.navigateBack() }


    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.settings)
        if (generatorOrigin != null) {
            // SettingsScreen keys its categories by their localized titles.
            settingsModel.select(getString(R.string.generator_tools_settings))
        }
        if (useNativeSettings) {
            val oldBar = view.findViewById<View>(R.id.appbar)
            val parent = oldBar.parent as android.view.ViewGroup
            val host = androidx.compose.ui.platform.ComposeView(requireContext())
            host.setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            oldBar.visibility = View.GONE
            parent.addView(host, parent.indexOfChild(oldBar), android.view.ViewGroup.LayoutParams(-1, -2))
            host.setContent {
                com.niefigger.hub.ui.compose.HubTheme {
                    val state by settingsModel.state.collectAsState()
                    val nested = state.category != null || state.query.isNotEmpty()
                    com.niefigger.hub.ui.compose.HubTopAppBar(
                        title = state.category ?: getString(R.string.settings),
                        onNavigation = { (requireActivity() as MainActivity).binding.drawerLayout.openDrawer(androidx.core.view.GravityCompat.START) },
                        onBack = if (nested || generatorOrigin != null) ({ requireActivity().onBackPressedDispatcher.onBackPressed() }) else null
                    )
                }
            }
        }

        if (childFragmentManager.findFragmentById(R.id.settings) == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.settings, if (useNativeSettings) NativeSettingsFragment() else SettingsPreferenceFragment())
                .commit()
        }
    }

}
