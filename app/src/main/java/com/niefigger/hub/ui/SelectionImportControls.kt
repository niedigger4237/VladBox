package com.niefigger.hub.ui

import android.content.Context
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.niefigger.hub.R
import com.niefigger.hub.database.ImportOutcome
import com.niefigger.hub.database.SelectionImport
import com.niefigger.hub.database.UserStrategy

/** Only read the widgets on confirmation, before dispatching work off the UI thread. */
internal class SelectionImportControls(context: Context, message: String, private val format: CheckBox) {
    private val prefs = context.getSharedPreferences("selection_import", Context.MODE_PRIVATE)
    private val strategies = listOf(UserStrategy.leastPing, UserStrategy.leastLoad,
        UserStrategy.random, UserStrategy.roundRobin)
    private fun flag(id: Int, value: Boolean) = CheckBox(format.context).apply {
        setText(id)
        isChecked = value
    }
    private val create = flag(R.string.asi_create, prefs.getBoolean("create", false))
    private val include = flag(R.string.ase_automatic, prefs.getBoolean("include", false))
    private val alongside = flag(R.string.asi_alongside, false)
    private val remember = flag(R.string.asi_remember, prefs.contains("create"))
    private val strategy = Spinner(context).apply {
        val names = listOf(R.string.ase_ping, R.string.ase_load, R.string.ase_random, R.string.ase_round)
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, names.map { context.getString(it) })
        setSelection(strategies.indexOfFirst { it.name == prefs.getString("strategy", null) }.coerceAtLeast(0))
        contentDescription = context.getString(R.string.ase_strategy)
    }

    val view = ScrollView(context).apply {
        val pad = (20 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad / 2, pad, 0)
        val layout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addView(layout)
        layout.addView(TextView(context).apply { text = message })
        layout.addView(format)
        layout.addView(create)
        val details = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply { setText(R.string.ase_strategy) })
            addView(strategy)
            addView(TextView(context).apply { setText(R.string.asi_defaults) })
            addView(include)
            addView(alongside)
            visibility = if (create.isChecked) View.VISIBLE else View.GONE
        }
        create.setOnCheckedChangeListener { _, checked ->
            details.visibility = if (checked) View.VISIBLE else View.GONE
        }
        layout.addView(details)
        layout.addView(remember)
    }

    fun confirm(): SelectionImport? {
        val choice = strategies[strategy.selectedItemPosition.coerceAtLeast(0)]
        val edit = prefs.edit().clear()
        if (remember.isChecked) edit.putBoolean("create", create.isChecked)
            .putBoolean("include", include.isChecked).putString("strategy", choice.name)
        edit.apply()
        // Consent to a second balancer is never carried into a different subscription.
        return if (create.isChecked) SelectionImport(choice, include.isChecked, alongside.isChecked) else null
    }
}

internal fun ImportOutcome.messageId() = when (this) {
    ImportOutcome.CREATED -> R.string.asi_created
    ImportOutcome.PROVIDER -> R.string.asi_provider
    ImportOutcome.EXISTS -> R.string.asi_exists
    ImportOutcome.SOURCE -> R.string.asi_source
    ImportOutcome.EMPTY -> R.string.asi_empty
    ImportOutcome.LIMIT -> R.string.asi_limit
    ImportOutcome.FAILED -> R.string.asi_failed
}
