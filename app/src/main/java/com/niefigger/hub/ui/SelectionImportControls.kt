package com.niefigger.hub.ui

import android.content.Context
import android.view.View
import android.widget.*
import com.niefigger.hub.R
import com.niefigger.hub.database.SelectionOverride
import com.niefigger.hub.database.SelectionDefaults
import com.niefigger.hub.database.SubscriptionBean

internal fun Context.selectionStatus(policy: SelectionDefaults) =
    getString(R.string.as_effective_status, resources.getStringArray(R.array.as_sub_modes)[policy.mode],
        resources.getStringArray(R.array.as_sub_cleanup)[if (policy.clean) 1 else 2])

internal class SelectionImportControls(context: Context, message: String, format: CheckBox) {
    private val mode = Spinner(context)
    private val cleanup = Spinner(context)
    val view = ScrollView(context).apply {
        val pad = (20 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad / 2, pad, 0)
        val layout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addView(layout)
        layout.addView(TextView(context).apply { text = message })
        layout.addView(format)
        val defaults = SelectionDefaults.read()
        val status = TextView(context)
        layout.addView(status)
        val details = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        fun option(spinner: Spinner, title: Int, choices: Int) {
            details.addView(TextView(context).apply { setText(title) })
            spinner.contentDescription = context.getString(title)
            spinner.adapter = ArrayAdapter.createFromResource(context, choices, android.R.layout.simple_spinner_dropdown_item)
            details.addView(spinner)
        }
        option(mode, R.string.as_sub_mode, R.array.as_sub_modes)
        option(cleanup, R.string.as_sub_remove, R.array.as_sub_cleanup)
        fun updateStatus() {
            val sub = SubscriptionBean().also { confirm().applyTo(it) }
            status.text = context.selectionStatus(defaults.effective(sub))
        }
        val listener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = updateStatus()
            override fun onNothingSelected(parent: AdapterView<*>?) = updateStatus()
        }
        mode.onItemSelectedListener = listener
        cleanup.onItemSelectedListener = listener
        updateStatus()
        layout.addView(Button(context).apply {
            setText(R.string.as_sub_options)
            setOnClickListener { details.visibility = if (details.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        })
        layout.addView(details)
    }

    fun confirm() = SelectionOverride(mode.selectedItemPosition.coerceAtLeast(0), cleanup.selectedItemPosition.coerceAtLeast(0))
}
