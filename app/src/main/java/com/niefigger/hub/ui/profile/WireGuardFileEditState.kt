package com.niefigger.hub.ui.profile

import com.niefigger.hub.fmt.wireguard.WireGuardBean

/** One document request per retained editor. Private keys never enter saved instance state. */
internal class WireGuardFileEditState {
    sealed interface Pending
    class ImportPicker : Pending
    class ImportPreview(val bean: WireGuardBean, val warnings: List<String>) : Pending
    class Export(val fileName: String, val text: String) : Pending

    var pending: Pending? = null
        private set

    fun beginImport(): ImportPicker? {
        if (pending != null) return null
        return ImportPicker().also { pending = it }
    }

    fun preview(picker: ImportPicker, bean: WireGuardBean, warnings: List<String>): ImportPreview? {
        if (pending !== picker) return null
        return ImportPreview(bean, warnings.toList()).also { pending = it }
    }

    fun beginExport(fileName: String, text: String): Export? {
        if (pending != null) return null
        return Export(fileName, text).also { pending = it }
    }

    fun consume(request: Pending): Boolean {
        if (pending !== request) return false
        pending = null
        return true
    }
}
