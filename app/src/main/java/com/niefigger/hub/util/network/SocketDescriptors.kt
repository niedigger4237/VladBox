@file:SuppressLint("SoonBlockedPrivateApi")

package com.niefigger.hub.util.network

import android.annotation.SuppressLint
import java.io.FileDescriptor
import java.net.Socket

/**
 * https://android.googlesource.com/platform/prebuilts/runtime/+/94fec32/appcompat/hiddenapi-light-greylist.txt#9466
 */

// Resolve Android-only hidden methods only when their accessors are used.
// Pure helpers such as urlSafe must also work on the host JVM.
private val socketGetFileDescriptor by lazy {
    Socket::class.java.getDeclaredMethod("getFileDescriptor\$")
}
val Socket.fileDescriptor get() = socketGetFileDescriptor.invoke(this) as FileDescriptor

private val getInt by lazy {
    FileDescriptor::class.java.getDeclaredMethod("getInt$")
}
val FileDescriptor.int get() = getInt.invoke(this) as Int
