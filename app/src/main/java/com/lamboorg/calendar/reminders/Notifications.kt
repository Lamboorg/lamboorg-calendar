package com.lamboorg.calendar.reminders

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.lamboorg.calendar.MainActivity
import com.lamboorg.calendar.R

object Notifications {
    const val CH_EVENTS = "events"
    const val CH_TASKS = "tasks"
    const val CH_UPDATES = "updates"
    const val CH_URGENT = "urgent_alarms"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_EVENTS, "Event reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reminders before calendar events"
                enableVibration(true)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_TASKS, "Task reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reminders for to-dos"
                enableVibration(true)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_UPDATES, "App updates", NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_URGENT, "Urgent alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Full-screen alarm for tasks and events marked Urgent"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 400, 600, 400, 600)
                setBypassDnd(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                setSound(
                    android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                        ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION),
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
            },
        )
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun openAppIntent(context: Context, extra: String? = null, value: String? = null, requestCode: Int = 0): PendingIntent {
        val i = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (extra != null) putExtra(extra, value)
        }
        return PendingIntent.getActivity(context, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun receiverIntent(context: Context, action: String, item: ReminderItem, requestCode: Int): PendingIntent {
        val i = Intent(context, AlarmReceiver::class.java).apply {
            this.action = action
            putExtra(AlarmReceiver.EXTRA_KEY, item.key)
            putExtra(AlarmReceiver.EXTRA_KIND, item.kind)
            putExtra(AlarmReceiver.EXTRA_REF, item.refId)
            putExtra(AlarmReceiver.EXTRA_TITLE, item.title)
            putExtra(AlarmReceiver.EXTRA_TEXT, item.text)
            putExtra(AlarmReceiver.EXTRA_URGENT, item.urgent)
        }
        return PendingIntent.getBroadcast(context, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun notificationId(key: String) = key.hashCode() and 0x7fffffff

    /** Android 14+ lets people switch off full-screen alarms per app. */
    fun canUseFullScreen(context: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    /** Urgent: rings (insistent alarm sound) and opens the full-screen alarm, even on the lock screen. */
    private fun showUrgent(context: Context, item: ReminderItem) {
        val id = notificationId(item.key)
        val full = Intent(context, com.lamboorg.calendar.ui.AlarmActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            putExtra(AlarmReceiver.EXTRA_KEY, item.key)
            putExtra(AlarmReceiver.EXTRA_KIND, item.kind)
            putExtra(AlarmReceiver.EXTRA_REF, item.refId)
            putExtra(AlarmReceiver.EXTRA_TITLE, item.title)
            putExtra(AlarmReceiver.EXTRA_TEXT, item.text)
            putExtra(AlarmReceiver.EXTRA_WHEN, item.eventStart ?: item.at)
            item.color?.let { putExtra(AlarmReceiver.EXTRA_COLOR, it) }
        }
        val fullPi = PendingIntent.getActivity(context, id, full, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val urgentItem = item.copy(urgent = true)
        val b = NotificationCompat.Builder(context, CH_URGENT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("⚠ " + item.title.ifBlank { "Urgent" })
            .setContentText(item.text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullPi, true)
            .setContentIntent(fullPi)
            .setWhen(item.eventStart ?: item.at)
            .addAction(0, "Snooze", receiverIntent(context, AlarmReceiver.ACTION_SNOOZE, urgentItem, id * 3 + 1))
            .addAction(0, "Turn off", receiverIntent(context, AlarmReceiver.ACTION_DISMISS, urgentItem, id * 3 + 2))
        val n = b.build().apply { flags = flags or android.app.Notification.FLAG_INSISTENT }
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (_: SecurityException) {
        }
    }

    fun show(context: Context, item: ReminderItem) {
        if (!canPost(context)) return
        if (item.urgent) return showUrgent(context, item)
        val id = notificationId(item.key)
        val isTask = item.kind == ReminderItem.KIND_TASK
        val b = NotificationCompat.Builder(context, if (isTask) CH_TASKS else CH_EVENTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(item.title.ifBlank { if (isTask) "To-do" else "Event" })
            .setContentText(item.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.text))
            .setCategory(if (isTask) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_EVENT)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setWhen(item.eventStart ?: item.at)
            .setShowWhen(true)
            .setContentIntent(openAppIntent(context, if (isTask) MainActivity.EXTRA_OPEN_TASKS else MainActivity.EXTRA_OPEN_DATE, item.dateArg, id))
            .addAction(0, "Snooze", receiverIntent(context, AlarmReceiver.ACTION_SNOOZE, item, id * 3 + 1))
        if (isTask) b.addAction(0, "Done", receiverIntent(context, AlarmReceiver.ACTION_DONE, item, id * 3 + 2))
        try {
            NotificationManagerCompat.from(context).notify(id, b.build())
        } catch (_: SecurityException) {
        }
    }

    fun cancel(context: Context, key: String) = NotificationManagerCompat.from(context).cancel(notificationId(key))
}
