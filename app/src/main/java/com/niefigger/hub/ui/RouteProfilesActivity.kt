package com.niefigger.hub.ui

import com.niefigger.hub.R
import android.os.Bundle
import android.os.Build
import com.google.android.material.color.MaterialColors
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.database.RouteProfiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Card-based selector for independent routing profiles. */
class RouteProfilesActivity : ThemedActivity() {
    private lateinit var cards: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        fun dp(n: Int) = (n * density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(12))
        }
        val header = TextView(this).apply {
            text = getString(R.string.routing_profiles_title)
            textSize = 23f
            setPadding(0, 0, 0, dp(16))
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(androidx.appcompat.widget.AppCompatImageButton(this@RouteProfilesActivity).apply {
                setImageResource(R.drawable.baseline_arrow_back_24)
                contentDescription = getString(R.string.sc_ui_back)
                setBackgroundResource(android.R.color.transparent)
                setOnClickListener { onBackPressedDispatcher.onBackPressed() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(header, LinearLayout.LayoutParams(0, -2, 1f))
        })
        val add = MaterialButton(this).apply {
            text = "+ New profile"
            isAllCaps = false
            cornerRadius = dp(18)
            setOnClickListener { nameDialog(null) }
        }
        root.addView(add)
        cards = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(cards) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 35) {
            ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
                val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                view.updatePadding(dp(16) + safe.left, dp(20) + safe.top, dp(16) + safe.right, dp(12) + safe.bottom)
                insets
            }
            ViewCompat.requestApplyInsets(root)
        }
        refresh()
    }

    private fun perform(action: () -> Unit) {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                refresh()
            } catch (e: Exception) {
                MaterialAlertDialogBuilder(this@RouteProfilesActivity)
                    .setMessage(e.message ?: getString(R.string.ui_operation_failed))
                    .setPositiveButton(android.R.string.ok, null).show()
            }
        }
    }

    private fun nameDialog(profileId: String?, duplicate: Boolean = false) {
        val input = EditText(this).apply {
            hint = getString(R.string.route_profile_name)
            setSingleLine(true)
            setPadding(32, 16, 32, 16)
            if (profileId != null) {
                val original = RouteProfiles.all().firstOrNull { it.id == profileId }?.name.orEmpty()
                setText(if (duplicate) "$original copy" else original)
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (duplicate) getString(R.string.routing_profile_duplicate) else if (profileId == null) getString(R.string.routing_profile_new) else getString(R.string.routing_profile_rename))
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotBlank()) perform {
                    if (profileId == null) RouteProfiles.create(name)
                    else if (duplicate) RouteProfiles.duplicate(profileId, name)
                    else RouteProfiles.rename(profileId, name)
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun refresh() {
        cards.removeAllViews()
        val snapshot = RouteProfiles.backupSnapshot()
        val density = resources.displayMetrics.density
        fun dp(n: Int) = (n * density).toInt()
        for (profile in snapshot.profiles) {
            val active = profile.id == snapshot.selected
            val card = MaterialCardView(this).apply {
                radius = dp(24).toFloat()
                cardElevation = 0f
                strokeWidth = if (active) dp(2) else 0
                if (Build.VERSION.SDK_INT >= 31) {
                    setCardBackgroundColor(getColor(if (active) android.R.color.system_accent1_50 else android.R.color.system_neutral2_50))
                    if (active) strokeColor = getColor(android.R.color.system_accent1_300)
                } else {
                    setCardBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface))
                    if (active) strokeColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary)
                }
                setContentPadding(dp(20), dp(18), dp(20), dp(18))
            }
            val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val title = TextView(this).apply {
                text = profile.name + if (active) "  ✓" else ""
                textSize = 20f
            }
            column.addView(title)
            val count = profile.rules.size
            column.addView(TextView(this).apply {
                text = "${profile.routeFinal} · $count rules"
                textSize = 13f
            })
            val actions = LinearLayout(this).apply { gravity = Gravity.END; orientation = LinearLayout.HORIZONTAL }
            fun action(label: String, click: () -> Unit) {
                actions.addView(MaterialButton(this).apply {
                    text = label
                    textSize = 12f
                    isAllCaps = false
                    cornerRadius = dp(14)
                    insetTop = 0
                    insetBottom = 0
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(dp(6), 0, dp(6), 0)
                    setOnClickListener { click() }
                }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
            }
            action(if (active) getString(R.string.editor_edit_rules) else getString(R.string.editor_select)) {
                if (active) finish() else perform { RouteProfiles.select(profile.id) }
            }
            action("Rename") { nameDialog(profile.id) }
            action("Duplicate") { nameDialog(profile.id, duplicate = true) }
            if (profile.id != "default" && !active) {
                action("Delete") {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(getString(R.string.routing_delete_named, profile.name))
                        .setMessage(getString(R.string.routing_delete_profile_message))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            perform { RouteProfiles.delete(profile.id) }
                        }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }
            }
            column.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            card.addView(column)
            cards.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(12)
            })
        }
    }
}
