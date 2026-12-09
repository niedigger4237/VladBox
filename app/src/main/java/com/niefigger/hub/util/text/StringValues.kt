package com.niefigger.hub.util.text

fun String?.blankAsNull(): String? = if (isNullOrBlank()) null else this
