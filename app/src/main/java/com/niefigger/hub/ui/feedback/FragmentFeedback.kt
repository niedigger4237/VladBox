package com.niefigger.hub.ui.feedback

import androidx.fragment.app.Fragment
import com.niefigger.hub.ui.MainActivity

fun Fragment.snackbar(textId: Int) = (requireActivity() as MainActivity).snackbar(textId)
fun Fragment.snackbar(text: CharSequence) = (requireActivity() as MainActivity).snackbar(text)
