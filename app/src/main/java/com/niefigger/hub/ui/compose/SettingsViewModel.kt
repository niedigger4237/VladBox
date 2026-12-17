package com.niefigger.hub.ui.compose

import androidx.lifecycle.ViewModel
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.bg.root.RootShell.Access
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SettingsUiState(
    val revision: Int = 0,
    val category: String? = null,
    val query: String = "",
    val rootAccess: Access = Access.UNKNOWN,
    val checkingRoot: Boolean = false,
)

class SettingsViewModel : ViewModel() {
    private val mutable = MutableStateFlow(SettingsUiState())
    val state = mutable.asStateFlow()
    fun beginRootCheck(): Boolean {
        if (mutable.value.checkingRoot) return false
        mutable.update { it.copy(checkingRoot = true) }
        return true
    }
    fun finishRootCheck(access: Access) = mutable.update {
        it.copy(rootAccess = access, checkingRoot = false, revision = it.revision + 1)
    }
    fun refresh() = mutable.update { it.copy(revision = it.revision + 1) }
    val canNavigateBack: Boolean get() = mutable.value.category != null || mutable.value.query.isNotEmpty()
    fun navigateBack(): Boolean {
        if (!canNavigateBack) return false
        select(null)
        return true
    }
    fun select(category: String?) = mutable.update { it.copy(category = category, query = "") }
    fun search(query: String) = mutable.update { it.copy(query = query) }
}

internal fun settingVisible(key: String?, mode: String, access: Access = Access.UNKNOWN): Boolean =
    SettingsVisibilityPolicy.visible(
        key, mode, access,
        dnsBootstrapPreset = { DataStore.dnsBootstrapPreset },
        dnsMain = { DataStore.dnsMain },
        tunAddressMode = { DataStore.tunAddressMode },
        ipv6Mode = { DataStore.ipv6Mode },
    )
