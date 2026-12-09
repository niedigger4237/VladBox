@file:Suppress("EXPERIMENTAL_API_USAGE")

package com.niefigger.hub.ktx

import androidx.fragment.app.Fragment
import kotlinx.coroutines.CoroutineScope
import com.niefigger.hub.util.coroutines.processCoroutineScope as ownedProcessCoroutineScope
import com.niefigger.hub.util.coroutines.block as ownedBlock
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher as ownedRunOnDefaultDispatcher
import com.niefigger.hub.util.coroutines.runOnLifecycleDispatcher as ownedRunOnLifecycleDispatcher
import com.niefigger.hub.util.coroutines.onDefaultDispatcher as ownedOnDefaultDispatcher
import com.niefigger.hub.util.coroutines.runOnIoDispatcher as ownedRunOnIoDispatcher
import com.niefigger.hub.util.coroutines.onIoDispatcher as ownedOnIoDispatcher
import com.niefigger.hub.util.coroutines.runOnMainDispatcher as ownedRunOnMainDispatcher
import com.niefigger.hub.util.coroutines.onMainDispatcher as ownedOnMainDispatcher
import com.niefigger.hub.util.coroutines.runBlockingOnMainDispatcher as ownedRunBlockingOnMainDispatcher

// Temporary source/JVM compatibility during the package relocation.
// Keep the original scope identity; do not create a second owner.
internal val processCoroutineScope = ownedProcessCoroutineScope

fun block(block: suspend CoroutineScope.() -> Unit): suspend CoroutineScope.() -> Unit =
    ownedBlock(block)

fun runOnDefaultDispatcher(block: suspend CoroutineScope.() -> Unit) =
    ownedRunOnDefaultDispatcher(block)

fun Fragment.runOnLifecycleDispatcher(block: suspend CoroutineScope.() -> Unit) =
    this.ownedRunOnLifecycleDispatcher(block)

suspend fun <T> onDefaultDispatcher(block: suspend CoroutineScope.() -> T) =
    ownedOnDefaultDispatcher(block)

fun runOnIoDispatcher(block: suspend CoroutineScope.() -> Unit) =
    ownedRunOnIoDispatcher(block)

suspend fun <T> onIoDispatcher(block: suspend CoroutineScope.() -> T) =
    ownedOnIoDispatcher(block)

fun runOnMainDispatcher(block: suspend CoroutineScope.() -> Unit) =
    ownedRunOnMainDispatcher(block)

suspend fun <T> onMainDispatcher(block: suspend CoroutineScope.() -> T) =
    ownedOnMainDispatcher(block)

fun runBlockingOnMainDispatcher(block: suspend CoroutineScope.() -> Unit) {
    ownedRunBlockingOnMainDispatcher(block)
}
