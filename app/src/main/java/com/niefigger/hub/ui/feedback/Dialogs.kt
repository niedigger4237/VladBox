package com.niefigger.hub.ui.feedback

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import java.util.Collections
import java.util.IdentityHashMap
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.R
import com.niefigger.hub.util.logging.Logs

fun Context.alert(text: String): AlertDialog {
    return MaterialAlertDialogBuilder(this).setTitle(R.string.error_title)
        .setMessage(text)
        .setPositiveButton(android.R.string.ok, null)
        .create()
}

fun Fragment.alert(text: String) = requireContext().alert(text)

/** Material dialogs may wrap the owning Activity in multiple themed contexts. */
internal fun Context.dialogActivity(): Activity? {
    val visited = Collections.newSetFromMap(IdentityHashMap<Context, Boolean>())
    var current: Context? = this
    while (current != null && visited.add(current)) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}

fun AlertDialog.tryToShow() {
    try {
        val activity = context.dialogActivity() ?: return
        if (!activity.isFinishing && !activity.isDestroyed && !isShowing) {
            show()
        }
    } catch (e: Exception) {
        Logs.e(e)
    }
}
