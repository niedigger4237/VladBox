package io.nekohasekai.sagernet.bg

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy.UPDATE
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteWorkManager
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.SubscriptionSchedulePolicy
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import java.util.concurrent.TimeUnit

object SubscriptionUpdater {

    private const val WORK_NAME = "SubscriptionUpdater"

    suspend fun reconfigureUpdater() {
        val manager = RemoteWorkManager.getInstance(app)
        val subscriptions = SagerDatabase.groupDao.subscriptions()
            .mapNotNull { it.subscription?.takeIf { sub -> sub.autoUpdate == true } }
        val schedule = SubscriptionSchedulePolicy.schedule(
            subscriptions.map { SubscriptionSchedulePolicy.Entry(it.autoUpdateDelay, it.lastUpdated.toLong()) },
            System.currentTimeMillis() / 1000L
        )
        if (schedule == null) {
            manager.cancelUniqueWork(WORK_NAME)
            return
        }

        // UPDATE preserves the existing unique periodic job instead of
        // cancelling an active refresh and immediately racing its replacement.
        manager.enqueueUniquePeriodicWork(
            WORK_NAME,
            UPDATE,
            PeriodicWorkRequest.Builder(UpdateTask::class.java, schedule.intervalMinutes, TimeUnit.MINUTES)
                .setInitialDelay(schedule.initialDelaySeconds, TimeUnit.SECONDS)
                .build()
        )
    }

    class UpdateTask(
        appContext: Context, params: WorkerParameters
    ) : CoroutineWorker(appContext, params) {

        val nm = NotificationManagerCompat.from(applicationContext)

        val notification = NotificationCompat.Builder(applicationContext, "service-subscription")
            .setWhen(0)
            .setTicker(applicationContext.getString(R.string.forward_success))
            .setContentTitle(applicationContext.getString(R.string.subscription_update))
            .setSmallIcon(R.drawable.ic_service_active)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)

        override suspend fun doWork(): Result {
            val ids = SagerDatabase.groupDao.subscriptions().map { it.id }
            try {
                for (id in ids) {
                    coroutineContext.ensureActive()
                    // Earlier downloads can take time. Check the latest group,
                    // connection policy and due time for each entry.
                    val profile = SagerDatabase.groupDao.getById(id) ?: continue
                    val subscription = profile.subscription ?: continue
                    if (profile.type != io.nekohasekai.sagernet.GroupType.SUBSCRIPTION ||
                        subscription.autoUpdate != true ||
                        (subscription.updateWhenConnectedOnly == true && !DataStore.serviceState.connected) ||
                        !SubscriptionSchedulePolicy.isDue(
                            SubscriptionSchedulePolicy.Entry(subscription.autoUpdateDelay, subscription.lastUpdated.toLong()),
                            System.currentTimeMillis() / 1000L
                        )) continue
                    Logs.d("work: updating " + profile.displayName())
                    notification.setContentText(
                        applicationContext.getString(R.string.subscription_update_message, profile.displayName())
                    )
                    // Notification permission/availability is not a prerequisite
                    // for updating a subscription.
                    try {
                        nm.notify(2, notification.build())
                    } catch (e: Exception) {
                        Logs.w(e)
                    }
                    GroupUpdater.executeUpdate(profile, false)
                }
                return Result.success()
            } finally {
                try { nm.cancel(2) } catch (e: Exception) { Logs.w(e) }
            }
        }
    }

}