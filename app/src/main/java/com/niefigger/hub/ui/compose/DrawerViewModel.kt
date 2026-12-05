package com.niefigger.hub.ui.compose

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import com.niefigger.hub.R

class DrawerViewModel : ViewModel() {
    val selection = MutableStateFlow(R.id.nav_configuration)
    val trafficVisible = MutableStateFlow(true)
}
