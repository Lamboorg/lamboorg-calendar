package com.lamboorg.calendar.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lamboorg.calendar.LamboorgApp
import com.lamboorg.calendar.proton.AuthRequiredException
import java.util.concurrent.TimeUnit

/** Background sync with Proton. WorkManager runs on JobScheduler, no Google services needed. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val g = (applicationContext as LamboorgApp).graph
        runCatching { g.taskSync.syncNow() }
        runCatching { g.ics.refreshAll() }
        runCatching { g.reminders.reschedule() }
        runCatching { if (g.prefs.current.mirrorToPhone) g.phone.sync() }
        val r = g.protonSync.syncNow()
        val err = r.exceptionOrNull()
        return when {
            err == null -> Result.success()
            err is AuthRequiredException -> Result.success() // nothing to retry until the user signs in
            runAttemptCount < 3 -> Result.retry()
            else -> Result.failure()
        }
    }

    companion object {
        private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedulePeriodic(context: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(net).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("proton-sync", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(net).build()
            WorkManager.getInstance(context).enqueueUniqueWork("proton-sync-now", ExistingWorkPolicy.REPLACE, req)
        }
    }
}
