package com.niefigger.hub.ui

import android.content.Context
import android.view.View
import android.widget.*
import com.niefigger.hub.R
import com.niefigger.hub.database.SelectionOverride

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
        val defaults = com.niefigger.hub.database.SelectionDefaults.read()
        layout.addView(TextView(context).apply {
            text = context.getString(R.string.as_global_status,
                resources.getStringArray(R.array.as_sub_modes)[defaults.mode],
                resources.getStringArray(R.array.as_sub_cleanup)[if (defaults.clean) 1 else 2])
        })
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
        layout.addView(Button(context).apply {
            setText(R.string.as_sub_options)
            setOnClickListener { details.visibility = if (details.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        })
        layout.addView(details)
    }

    fun confirm() = SelectionOverride(mode.selectedItemPosition.coerceAtLeast(0), cleanup.selectedItemPosition.coerceAtLeast(0))
}
