package com.niefigger.hub.ui.importing

import androidx.lifecycle.ViewModel

/** Retains only unconfirmed import requests across Activity recreation. */
internal class MainImportViewModel : ViewModel() {
    val inbox = MainImportInbox()
}
