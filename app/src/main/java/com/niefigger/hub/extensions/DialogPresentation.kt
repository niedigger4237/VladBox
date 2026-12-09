package com.niefigger.hub.extensions

import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager

@JvmOverloads
fun DialogFragment.showAllowingStateLoss(fragmentManager: FragmentManager, tag: String? = null) {
    if (!fragmentManager.isStateSaved) show(fragmentManager, tag)
}
