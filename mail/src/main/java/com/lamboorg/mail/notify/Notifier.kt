package com.lamboorg.mail.notify

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.app.Notification
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lamboorg.mail.MainActivity
import com.lamboorg.mail.R
import com.lamboorg.mail.core.MailAction
import com.lamboorg.mail.core.MailRepository
import com.lamboorg.mail.core.Targets
import com.lamboorg.mail.data.AccountEntity
import com.lamboorg.mail.data.MessageEntity
import com.lamboorg.mail.data.SystemFolder
import com.lamboorg.mail.graph
import kotlinx.coroutines.launch

class Notifier(private val ctx: Context, private val repo: MailRepository) {
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    fun createChannels() {
        // Old channels from 0.1–0.3 (some phones keep them silent); per-account channels replace them.
        nm.deleteNotificationChannel(CH_MAIL)
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, "Sending & sync", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Sending progress and sign-in problems"
            },
        )
    }

    fun channelId(acc: AccountEntity) = "inbox2_${acc.id}"

    /** One channel per account (own sound per account in Android's settings), set to sound + pop up. */
    fun ensureChannel(acc: AccountEntity): String {
        val id = channelId(acc)
        nm.deleteNotificationChannel("mail_${acc.id}")
        if (nm.getNotificationChannel(id) == null) {
            nm.createNotificationChannelGroup(NotificationChannelGroup("acc_${acc.id}", acc.email))
            nm.createNotificationChannel(
                NotificationChannel(id, "New mail · ${acc.email}", NotificationManager.IMPORTANCE_HIGH).apply {
                    group = "acc_${acc.id}"
                    description = "Sound and pop-up for every new message"
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 180, 120, 180)
                    enableLights(true)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    setShowBadge(true)
                },
            )
        }
        return id
    }

    /** Why new-mail notifications might not make sound or pop up (empty = all good). */
    fun problems(acc: AccountEntity): List<String> {
        val out = ArrayList<String>()
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) { out += "Notifications are off for the app"; return out }
        if (!acc.notify) out += "Notifications are off for ${acc.email}"
        val ch = nm.getNotificationChannel(ensureChannel(acc))
        when {
            ch == null -> {}
            ch.importance == NotificationManager.IMPORTANCE_NONE -> out += "${acc.email}: blocked in Android's settings"
            ch.importance < NotificationManager.IMPORTANCE_DEFAULT -> out += "${acc.email}: set to Silent in Android's settings"
            ch.importance < NotificationManager.IMPORTANCE_HIGH -> out += "${acc.email}: \"Pop on screen\" is off"
        }
        if (nm.currentInterruptionFilter in setOf(NotificationManager.INTERRUPTION_FILTER_PRIORITY, NotificationManager.INTERRUPTION_FILTER_NONE, NotificationManager.INTERRUPTION_FILTER_ALARMS)) {
            out += "Do Not Disturb is on, so mail arrives silently"
        }
        return out
    }

    suspend fun show(fresh: Map<AccountEntity, List<MessageEntity>>) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        val previews = repo.prefs.current.notificationPreview
        for ((acc, list) in fresh) {
            if (!acc.notify) continue
            val channel = ensureChannel(acc)
            val group = "group_${acc.id}"
            val summary = NotificationCompat.Builder(ctx, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(acc.color)
                .setContentTitle(acc.email)
                .setContentText("${list.size} new")
                .setGroup(group)
                .setGroupSummary(true)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setAutoCancel(true)
                .setContentIntent(openIntent(acc.id, null))
                .build()
            runCatching { NotificationManagerCompat.from(ctx).notify(tag(acc.id), 0, summary) }
            for (m in list.sortedBy { it.time }.takeLast(8)) {
                val preview = if (previews) runCatching { repo.open(acc, m.id).plain.take(400) }.getOrNull() else null
                val logo: Bitmap? = runCatching { ctx.graph.images.logoBytes(m.fromAddress, false)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
                val title = m.fromName.ifBlank { m.fromAddress }
                val subject = m.subject.ifBlank { "(no subject)" }
                val big = if (preview.isNullOrBlank()) subject else "$subject\n$preview"
                val n = NotificationCompat.Builder(ctx, channel)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setColor(acc.color)
                    .setContentTitle(title)
                    .setContentText(subject)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(big))
                    .setSubText(acc.email)
                    .setLargeIcon(logo)
                    .setWhen(m.time * 1000)
                    .setShowWhen(true)
                    .setCategory(NotificationCompat.CATEGORY_EMAIL)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .setGroup(group)
                    .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                    .setVibrate(longArrayOf(0, 180, 120, 180))
                    .setDefaults(NotificationCompat.DEFAULT_ALL)
                    .setContentIntent(openIntent(acc.id, m))
                    .addAction(0, "Archive", actionIntent(acc.id, m, ACTION_ARCHIVE))
                    .addAction(0, "Mark read", actionIntent(acc.id, m, ACTION_READ))
                    .addAction(0, "Trash", actionIntent(acc.id, m, ACTION_TRASH))
                    .build()
                runCatching { NotificationManagerCompat.from(ctx).notify(tag(acc.id), m.id.hashCode(), n) }
            }
        }
    }

    fun cancel(accountId: String, messageId: String) = nm.cancel(tag(accountId), messageId.hashCode())

    fun cancelAll(accountId: String) {
        nm.activeNotifications.filter { it.tag == tag(accountId) }.forEach { nm.cancel(it.tag, it.id) }
    }

    private fun tag(accountId: String) = "mail:$accountId"

    private fun openIntent(accountId: String, m: MessageEntity?): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_ACCOUNT, accountId)
        if (m != null) i.putExtra(MainActivity.EXTRA_THREAD, m.threadId).putExtra(MainActivity.EXTRA_MESSAGE, m.id)
        return PendingIntent.getActivity(ctx, (accountId + (m?.id ?: "")).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun actionIntent(accountId: String, m: MessageEntity, action: String): PendingIntent {
        val i = Intent(ctx, NotificationActionReceiver::class.java)
            .setAction(action)
            .putExtra(MainActivity.EXTRA_ACCOUNT, accountId)
            .putExtra(MainActivity.EXTRA_MESSAGE, m.id)
        return PendingIntent.getBroadcast(ctx, (action + m.id).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        const val CH_MAIL = "mail"
        const val CH_STATUS = "status"
        const val ACTION_ARCHIVE = "com.lamboorg.mail.ARCHIVE"
        const val ACTION_READ = "com.lamboorg.mail.READ"
        const val ACTION_TRASH = "com.lamboorg.mail.TRASH"
    }
}

class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val g = context.graph
        val accountId = intent.getStringExtra(MainActivity.EXTRA_ACCOUNT) ?: return
        val messageId = intent.getStringExtra(MainActivity.EXTRA_MESSAGE) ?: return
        val action = when (intent.action) {
            Notifier.ACTION_ARCHIVE -> MailAction.Move(SystemFolder.ARCHIVE)
            Notifier.ACTION_TRASH -> MailAction.Move(SystemFolder.TRASH)
            Notifier.ACTION_READ -> MailAction.Read(true)
            else -> return
        }
        g.notifier.cancel(accountId, messageId)
        val pending = goAsync()
        g.scope.launch {
            try {
                val acc = g.db.accounts().get(accountId) ?: return@launch
                runCatching { g.repo.act(acc, Targets(messageIds = listOf(messageId)), action, SystemFolder.INBOX) }
            } finally {
                pending.finish()
            }
        }
    }
}
