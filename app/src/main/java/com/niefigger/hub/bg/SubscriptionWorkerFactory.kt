package com.niefigger.hub.bg

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters

/** WorkManager persists the worker's binary class name in WorkSpec. */
internal object SubscriptionWorkerFactory : WorkerFactory() {
    private const val LEGACY_UPDATE_TASK =
        "io.nekohasekai.sagernet.bg.SubscriptionUpdater\$UpdateTask"

    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters
    ): ListenableWorker? = when (workerClassName) {
        LEGACY_UPDATE_TASK -> SubscriptionUpdater.UpdateTask(appContext, workerParameters)
        else -> null // WorkManager's default factory handles all current/other workers.
    }
}
