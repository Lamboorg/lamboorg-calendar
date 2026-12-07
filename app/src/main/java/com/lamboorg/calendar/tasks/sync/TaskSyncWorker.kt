package com.lamboorg.calendar.tasks.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lamboorg.calendar.LamboorgApp
import java.util.concurrent.TimeUnit

/**
 * Backup for the quick sync after a change: if the app gets closed or killed before
 * that upload finishes, this still pushes the change out shortly after.
 */
class TaskSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val g = (applicationContext as LamboorgApp).graph
        if (!g.taskSync.enabled()) return Result.success()
        return if (g.taskSync.syncNow().isSuccess || runAttemptCount >= 4) Result.success() else Result.retry()
    }

    companion object {
        fun schedule(context: Context, delaySeconds: Long = 30) {
            val req = OneTimeWorkRequestBuilder<TaskSyncWorker>()
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("task-sync-after-change", ExistingWorkPolicy.REPLACE, req)
        }
    }
}
