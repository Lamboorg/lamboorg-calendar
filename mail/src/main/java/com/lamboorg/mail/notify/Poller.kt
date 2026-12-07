package com.lamboorg.mail.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lamboorg.mail.graph
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * New-mail checks without Google's push service: an exact alarm wakes the app every few minutes
 * (it's allowed to use the network for a moment even in Doze), and the app asks Proton's event
 * feed what's new. WorkManager is a slower backup in case alarms get blocked.
 */
object Poller {
    private const val REQ = 4201

    private fun intent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, REQ, Intent(ctx, PollReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun schedule(ctx: Context) {
        val minutes = ctx.graph.prefs.current.pollMinutes
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(intent(ctx))
        if (minutes > 0) {
            val at = System.currentTimeMillis() + minutes * 60_000L
            val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(ctx))
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(ctx))
        }
        val backup = PeriodicWorkRequestBuilder<PollWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("mail-poll", ExistingPeriodicWorkPolicy.KEEP, backup)
    }

    /** One round: ask every account what's new and notify. */
    suspend fun runOnce(ctx: Context) {
        val g = ctx.graph
        val fresh = g.repo.poll()
        if (fresh.isNotEmpty() && !g.inForeground) g.notifier.show(fresh)
    }
}

class PollReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        val wl = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LamboorgMail:poll")
        wl.acquire(40_000)
        app.graph.scope.launch {
            try {
                withTimeoutOrNull(35_000) { runCatching { Poller.runOnce(app) } }
            } finally {
                Poller.schedule(app)
                if (wl.isHeld) wl.release()
                pending.finish()
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Poller.schedule(context.applicationContext)
    }
}

class PollWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        runCatching { Poller.runOnce(applicationContext) }
        // Re-arm the alarm in case the system dropped it.
        Poller.schedule(applicationContext)
        return Result.success()
    }
}
