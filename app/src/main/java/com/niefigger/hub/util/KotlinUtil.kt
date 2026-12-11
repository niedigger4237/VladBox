package com.niefigger.hub.util

import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.util.logging.Logs
import java.io.File
import java.util.Locale

// NieFiggerHub Class

const val KB = 1024L
const val MB = KB * 1024
const val GB = MB * 1024

fun NieFiggerHub.cleanWebview() {
    var pathToClean = "app_webview"
    if (isBgProcess) pathToClean += "_$process"
    try {
        val dataDir = filesDir.parentFile!!
        File(dataDir, "$pathToClean/BrowserMetrics").recreate(true)
        File(dataDir, "$pathToClean/BrowserMetrics-spare.pma").recreate(false)
    } catch (e: Exception) {
        Logs.e(e)
    }
}

fun File.recreate(dir: Boolean) {
    if (parentFile?.isDirectory != true) return
    if (dir && !isFile) {
        if (exists()) deleteRecursively()
        createNewFile()
    } else if (!dir && !isDirectory) {
        if (exists()) delete()
        mkdir()
    }
}

// Traffic display

fun Long.toBytesString(locale: Locale): String {
    val size = this.toDouble()
    return when {
        this >= GB -> String.format(locale, "%.2f GiB", size / GB)
        this >= MB -> String.format(locale, "%.2f MiB", size / MB)
        this >= KB -> String.format(locale, "%.2f KiB", size / KB)
        else -> "$this Bytes"
    }
}

// List

fun String.listByLineOrComma(): List<String> {
    return this.split(",","\n").map { it.trim() }.filter { it.isNotEmpty() }
}
