package com.lamboorg.calendar.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lamboorg.calendar.LamboorgApp
import com.lamboorg.calendar.data.db.SnoozeEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val g = (context.applicationContext as LamboorgApp).graph
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                when (intent.action) {
                    ACTION_FIRE -> g.reminders.fire()
                    ACTION_SNOOZE -> {
                        val key = intent.getStringExtra(EXTRA_KEY) ?: return@launch
                        Notifications.cancel(context, key)
                        val at = System.currentTimeMillis() + 10 * 60_000L
                        g.db.snoozes().put(
                            SnoozeEntity(
                                key = "s:$key:$at",
                                title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                                text = intent.getStringExtra(EXTRA_TEXT).orEmpty(),
                                at = at,
                                kind = intent.getStringExtra(EXTRA_KIND) ?: ReminderItem.KIND_EVENT,
                                refId = intent.getStringExtra(EXTRA_REF).orEmpty(),
                            ),
                        )
                        g.reminders.reschedule()
                    }
                    ACTION_DONE -> {
                        val key = intent.getStringExtra(EXTRA_KEY) ?: return@launch
                        Notifications.cancel(context, key)
                        intent.getStringExtra(EXTRA_REF)?.let { g.tasks.setDone(it, true) }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.lamboorg.calendar.FIRE"
        const val ACTION_SNOOZE = "com.lamboorg.calendar.SNOOZE"
        const val ACTION_DONE = "com.lamboorg.calendar.DONE"
        const val EXTRA_KEY = "key"
        const val EXTRA_KIND = "kind"
        const val EXTRA_REF = "ref"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val g = (context.applicationContext as LamboorgApp).graph
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                g.reminders.reschedule()
            } finally {
                pending.finish()
            }
        }
    }
}
