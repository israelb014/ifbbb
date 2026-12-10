package com.ibfix.ifbbb.engine

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

object Workers {
    private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun scheduleDaily(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<DailyWorker>(24, TimeUnit.HOURS)
            .setConstraints(net)
            .setInitialDelay(1, TimeUnit.HOURS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("ifbbb_daily", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun scheduleCloudRetry(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<CloudRetryWorker>()
            .setConstraints(net)
            .setInitialDelay(30, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("ifbbb_cloud_retry", ExistingWorkPolicy.KEEP, req)
    }
}

/** Daily: republish the rules envelope, flush history, check for an app update. */
class DailyWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val e = Engine.get() ?: return Result.retry()
        e.ensureServiceRunning(applicationContext)
        e.scheduler.rescheduleAll()
        var ok = true
        if (e.cloud.configured) {
            runCatching { e.cloud.ensureRegistered() }
            ok = e.cloud.publishRules() and e.cloud.flushHistory()
            runCatching { e.cloud.pollRules() }
        }
        val info = e.updater.check()
        if (info != null && e.repoKv("notified_version") != info.version) {
            val n = Notif.builder(applicationContext, Notif.CH_UPDATES)
                .setContentTitle("גרסה חדשה זמינה")
                .setContentText("ifbbb ${info.version} — הקש כדי לעדכן")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(Notif.appIntent(applicationContext, 7))
                .setAutoCancel(true).build()
            if (Notif.post(applicationContext, Notif.ID_UPDATE, n)) e.repoKv("notified_version", info.version)
        }
        return if (ok) Result.success() else Result.retry()
    }
}

/** Retries failed cloud publishes (rules envelope / history queue) once the network is back. */
class CloudRetryWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val e = Engine.get() ?: return Result.retry()
        if (!e.cloud.configured) return Result.success()
        var ok = true
        if (e.cloud.hasPendingWebs()) ok = e.cloud.publishWebs()
        if (e.cloud.hasPendingRules()) ok = e.cloud.publishRules() && ok
        ok = e.cloud.flushHistory() && ok
        return if (ok || runAttemptCount > 8) Result.success() else Result.retry()
    }
}
