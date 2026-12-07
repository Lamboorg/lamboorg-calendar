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
        nm.createNotificationChannel(
            NotificationChannel(CH_MAIL, "New mail", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "A notification for every new message in your inbox"
                enableLights(true)
                enableVibration(true)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, "Sending & sync", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Sending progress and sign-in problems"
            },
        )
    }

    private fun channelFor(acc: AccountEntity): String {
        // One channel per account so each can have its own sound in the system settings.
        val id = "mail_${acc.id}"
        if (nm.getNotificationChannel(id) == null) {
            nm.createNotificationChannelGroup(NotificationChannelGroup("acc_${acc.id}", acc.email))
            nm.createNotificationChannel(
                NotificationChannel(id, "New mail · ${acc.email}", NotificationManager.IMPORTANCE_HIGH).apply {
                    group = "acc_${acc.id}"
                    enableVibration(true)
                },
            )
        }
        return id
    }

    suspend fun show(fresh: Map<AccountEntity, List<MessageEntity>>) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        val previews = repo.prefs.current.notificationPreview
        for ((acc, list) in fresh) {
            if (!acc.notify) continue
            val channel = channelFor(acc)
            val group = "group_${acc.id}"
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
                    .setContentIntent(openIntent(acc.id, m))
                    .addAction(0, "Archive", actionIntent(acc.id, m, ACTION_ARCHIVE))
                    .addAction(0, "Mark read", actionIntent(acc.id, m, ACTION_READ))
                    .addAction(0, "Trash", actionIntent(acc.id, m, ACTION_TRASH))
                    .build()
                runCatching { NotificationManagerCompat.from(ctx).notify(tag(acc.id), m.id.hashCode(), n) }
            }
            val summary = NotificationCompat.Builder(ctx, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(acc.color)
                .setContentTitle(acc.email)
                .setContentText("${list.size} new")
                .setGroup(group)
                .setGroupSummary(true)
                .setAutoCancel(true)
                .setContentIntent(openIntent(acc.id, null))
                .build()
            runCatching { NotificationManagerCompat.from(ctx).notify(tag(acc.id), 0, summary) }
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
