package com.niefigger.hub.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.group.RawUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun Context.copyGeneratedConfiguration(text: String) {
    val clip = ClipData.newPlainText("config", text)
    if (Build.VERSION.SDK_INT >= 24) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
    }
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
}

internal fun Context.shareGeneratedConfiguration(text: String) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(intent, "Share configuration"))
}

internal fun ContentResolver.writeGeneratedConfiguration(uri: Uri, text: String) {
    val bytes = text.toByteArray(Charsets.UTF_8)
    try {
        requireNotNull(openOutputStream(uri, "wt")).use { it.write(bytes) }
    } finally {
        bytes.fill(0)
    }
}

internal suspend fun importGeneratedWireGuard(name: String, text: String): Int = withContext(Dispatchers.IO) {
    try {
        val profiles = RawUpdater.parseWireGuard(text)
        if (profiles.isEmpty()) return@withContext 0
        val group = DataStore.selectedGroupForImport()
        for (bean in profiles) {
            bean.name = name
            ProfileManager.createProfile(group, bean)
        }
        DataStore.editingGroup = group
        profiles.size
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0
    }
}
