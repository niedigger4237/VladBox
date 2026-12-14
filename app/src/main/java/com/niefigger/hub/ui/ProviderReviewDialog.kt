package com.niefigger.hub.ui

import android.widget.*
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.R
import com.niefigger.hub.fmt.internal.DefinitionProblem
import com.niefigger.hub.subscription.parse.ProviderReview
import com.niefigger.hub.subscription.parse.ReviewDecision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

private fun label(text: String) = text.take(160).filterNot {
    it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()
}

private fun reason(problem: DefinitionProblem?) = when (problem) {
    null -> R.string.pr_ready
    DefinitionProblem.XHTTP_MODE -> R.string.as_xhttp_mode
    DefinitionProblem.XHTTP_DOWNLOAD -> R.string.as_xhttp_download
    DefinitionProblem.XHTTP_EXTRA -> R.string.as_xhttp_extra
    DefinitionProblem.XHTTP_TLS -> R.string.as_xhttp_tls
    DefinitionProblem.XHTTP_NETWORK -> R.string.as_xhttp_network
    DefinitionProblem.XHTTP_RUNTIME -> R.string.as_xhttp_runtime
    DefinitionProblem.XHTTP_ADDRESS -> R.string.as_xhttp_address
    DefinitionProblem.UNSUPPORTED_STRATEGY -> R.string.pr_strategy
    DefinitionProblem.UNSUPPORTED_STRATEGY_SETTINGS -> R.string.pr_weights
    DefinitionProblem.UNSUPPORTED_TRANSPORT, DefinitionProblem.UNSUPPORTED_TRANSPORT_SETTINGS -> R.string.pr_transport
    DefinitionProblem.UNSUPPORTED_OBSERVER, DefinitionProblem.INCOMPLETE_MONITOR_COVERAGE -> R.string.pr_monitor
    DefinitionProblem.INVALID_MEMBER_REFERENCE -> R.string.pr_dependency
    DefinitionProblem.LIMIT_EXCEEDED -> R.string.pr_limit
    else -> R.string.subscription_invalid_config
}

internal fun FragmentActivity.providerReview(title: String, subscription: Boolean): ReviewDecision = { report ->
    withContext(Dispatchers.Main.immediate) {
        if (isFinishing || isDestroyed) throw CancellationException()
        suspendCancellableCoroutine<Set<Int>> { continuation ->
            val rows = report.rows
            val selected = mutableSetOf<Int>()
            if (report.complete) selected.addAll(rows.indices)
            val builder = MaterialAlertDialogBuilder(this@providerReview)
            val ctx = builder.context
            val body = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad / 2, pad, pad / 2)
            }
            body.addView(TextView(ctx).apply {
                text = getString(R.string.pr_summary, report.documents, rows.size, report.compatible,
                    report.incompatible, report.physical) + "\n" + (report.blocked?.let {
                    getString(R.string.pr_blocked) + " " + getString(reason(it))
                } ?: getString(if (subscription) R.string.pr_refresh else R.string.pr_static))
            })
            val list = ListView(ctx)
            body.addView(list, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.38).toInt()))
            val dialog = builder.setTitle(label(title).ifBlank { getString(R.string.pr_title) })
                .setView(body)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.pr_select) { _, _ ->
                    if (continuation.isActive && selected.isNotEmpty() && report.blocked == null)
                        continuation.resume(selected.toSet())
                }.create()
            fun update() {
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.apply {
                    isEnabled = selected.isNotEmpty() && report.blocked == null
                    text = if (report.complete && selected.size == rows.size) getString(R.string.pr_all)
                        else getString(R.string.pr_select_count, selected.size)
                }
            }
            list.adapter = object : BaseAdapter() {
                override fun getCount() = rows.size
                override fun getItem(position: Int) = rows[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun areAllItemsEnabled() = false
                override fun isEnabled(position: Int) =
                    report.blocked == null && rows[position].state == ProviderReview.State.READY

                override fun getView(position: Int, recycled: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                    val row = getItem(position)
                    val title = label(row.name.ifBlank { row.tag })
                    val tag = label(row.tag)
                    val display = if (tag.isBlank() || title.endsWith(tag)) title else "$title · $tag"
                    val enabled = isEnabled(position)
                    return (recycled as? CheckBox ?: CheckBox(ctx)).apply {
                        setOnCheckedChangeListener(null)
                        text = getString(R.string.pr_row, row.document, display,
                            label(row.strategy), row.members, getString(reason(row.reason)))
                        isEnabled = enabled
                        isChecked = position in selected
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) selected.add(position) else selected.remove(position)
                            update()
                        }
                    }
                }
            }
            val observer = object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) { dialog.dismiss() }
            }
            lifecycle.addObserver(observer)
            dialog.setOnDismissListener {
                lifecycle.removeObserver(observer)
                if (continuation.isActive) continuation.cancel()
            }
            continuation.invokeOnCancellation { runOnUiThread { dialog.dismiss() } }
            dialog.show()
            update()
        }
    }
}
