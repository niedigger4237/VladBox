package com.niefigger.hub.bg

import android.os.RemoteCallbackList
import android.os.RemoteException
import com.niefigger.hub.aidl.IHubServiceCallback
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One callback registry per Binder; preserves the original registration and broadcast protocol. */
internal class ServiceCallbackRegistry {
    private val callbacks = object : RemoteCallbackList<IHubServiceCallback>() {
        override fun onCallbackDied(callback: IHubServiceCallback?, cookie: Any?) {
            if (callback != null) callbackIdMap.remove(callback)
            super.onCallbackDied(callback, cookie)
        }
    }

    val callbackIdMap: MutableMap<IHubServiceCallback, Int> = java.util.concurrent.ConcurrentHashMap()

    fun registerCallback(cb: IHubServiceCallback, id: Int) {
        if (!callbackIdMap.containsKey(cb)) {
            callbacks.register(cb)
        }
        callbackIdMap[cb] = id
    }

    private val broadcastMutex = Mutex()

    suspend fun broadcast(work: (IHubServiceCallback) -> Unit) {
        broadcastMutex.withLock {
            val count = callbacks.beginBroadcast()
            try {
                repeat(count) {
                    try {
                        work(callbacks.getBroadcastItem(it))
                    } catch (_: RemoteException) {
                    } catch (_: Exception) {
                    }
                }
            } finally {
                callbacks.finishBroadcast()
            }
        }
    }

    fun unregisterCallback(cb: IHubServiceCallback) {
        callbackIdMap.remove(cb)
        callbacks.unregister(cb)
    }

    fun kill() {
        callbacks.kill()
    }
}
