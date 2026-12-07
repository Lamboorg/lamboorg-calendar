package com.lamboorg.calendar.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.lamboorg.calendar.AppGraph
import com.lamboorg.calendar.calendar.Instances
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

data class ReminderItem(
    val key: String,
    val at: Long,
    val kind: String,
    val refId: String,
    val title: String,
    val text: String,
    val eventStart: Long? = null,
    val dateArg: String? = null,
    /** Rings as a full-screen alarm. */
    val urgent: Boolean = false,
    val color: Int? = null,
) {
    companion object {
        const val KIND_EVENT = "event"
        const val KIND_TASK = "task"
        const val KIND_SNOOZE = "snooze"
    }
}

/**
 * Local reminders that work without Google Play services: one exact alarm is
 * always armed for the next reminder; when it fires we post everything that is
 * due and arm the next one. Rescheduled on every data change, boot and clock change.
 */
class ReminderScheduler(private val g: AppGraph) {
    private val lock = Mutex()
    private val ctx: Context get() = g.context

    /** Every reminder whose trigger time is in (from, to]. */
    suspend fun upcoming(from: Long, to: Long): List<ReminderItem> {
        val zone = ZoneId.systemDefault()
        val out = ArrayList<ReminderItem>()
        val calendars = g.db.calendars().all().associateBy { it.id }
        val events = g.db.events().allVisible()
        // Our own per-event settings first (they work for read-only calendars and sync), then the event's, then the calendar's.
        val meta = g.db.eventMeta().all().associateBy { it.key }
        // Reminders can be up to 4 weeks before an event (or after start for all-day ones).
        val windowStart = Instant.ofEpochMilli(from).minusSeconds(86_400)
        val windowEnd = Instant.ofEpochMilli(to).plusSeconds(29L * 86_400)
        val timeFmt = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        val dateFmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        for (inst in Instances.expandRange(events, calendars, windowStart, windowEnd, windowStart, windowEnd)) {
            if (inst.event.status == "CANCELLED") continue
            val cal = calendars[inst.event.calendarId] ?: continue
            val em = meta[inst.event.uid]
            val minutesList = em?.reminderList()
                ?: inst.event.reminders?.split(',')?.mapNotNull { it.trim().toIntOrNull() }
                ?: (if (inst.allDay) cal.defaultFullDay else cal.defaultPartDay).split(',').mapNotNull { it.trim().toIntOrNull() }
            val startMoment = inst.startMoment(zone)
            for (m in minutesList.distinct()) {
                val at = startMoment - m * 60_000L
                if (at <= from || at > to) continue
                val startZ = Instant.ofEpochMilli(inst.start).atZone(zone)
                val whenText = if (inst.allDay) "All day · " + inst.startDate(zone).format(dateFmt)
                else startZ.format(timeFmt) + "–" + Instant.ofEpochMilli(inst.end).atZone(zone).format(timeFmt) +
                    (if (startZ.toLocalDate() != Instant.ofEpochMilli(at).atZone(zone).toLocalDate()) " · " + startZ.toLocalDate().format(dateFmt) else "")
                out += ReminderItem(
                    key = "e:${inst.key}:$m",
                    at = at,
                    kind = ReminderItem.KIND_EVENT,
                    refId = inst.event.id,
                    title = inst.event.title,
                    text = whenText + if (inst.event.location.isNotBlank()) " · ${inst.event.location}" else "",
                    eventStart = startMoment,
                    dateArg = inst.startDate(zone).toString(),
                    urgent = em?.urgent == true,
                    color = inst.event.color ?: cal.color,
                )
            }
        }
        for (t in g.db.tasks().active()) {
            val at = t.remindAtUtc ?: continue
            if (t.done || at <= from || at > to) continue
            val due = t.dueUtc?.let { Instant.ofEpochMilli(it).atZone(zone) }
            out += ReminderItem(
                key = "t:${t.uuid}:$at",
                at = at,
                kind = ReminderItem.KIND_TASK,
                refId = t.uuid,
                title = t.title,
                text = when {
                    due == null -> "To-do"
                    t.dueHasTime -> "Due " + due.format(timeFmt) + " · " + due.toLocalDate().format(dateFmt)
                    else -> "Due " + due.toLocalDate().format(dateFmt)
                },
                eventStart = t.dueUtc,
                urgent = t.urgent,
            )
        }
        for (s in g.db.snoozes().all()) {
            if (s.at <= from || s.at > to) continue
            out += ReminderItem(key = s.key, at = s.at, kind = s.kind, refId = s.refId, title = s.title, text = s.text, urgent = s.urgent)
        }
        out.sortBy { it.at }
        return out
    }

    suspend fun reschedule() = lock.withLock {
        val now = System.currentTimeMillis()
        var from = g.prefs.lastReminderScan
        // First run, or the phone was off for a long time: don't replay old reminders.
        if (from == 0L || from < now - 60 * 60_000L) {
            from = now - (if (from == 0L) 0L else 60 * 60_000L)
            g.prefs.lastReminderScan = from
        }
        val next = upcoming(from, now + 14L * 86_400_000L).firstOrNull()
        // Wake at least twice a day so new recurring instances get scheduled.
        val at = next?.at ?: (now + 12 * 3_600_000L)
        arm(maxOf(at, now + 1000))
    }

    /** Called by the alarm: post everything due, then arm the next alarm. */
    suspend fun fire() {
        val due = lock.withLock {
            val now = System.currentTimeMillis()
            val from = g.prefs.lastReminderScan.takeIf { it > 0 && it > now - 60 * 60_000L } ?: (now - 60 * 60_000L)
            val until = now + 30_000L
            val items = upcoming(from, until)
            g.prefs.lastReminderScan = until
            items
        }
        for (item in due) {
            Notifications.show(ctx, item)
            if (item.kind == ReminderItem.KIND_SNOOZE || item.key.startsWith("s:")) g.db.snoozes().removeKey(item.key)
        }
        reschedule()
    }

    private fun arm(at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 1,
            Intent(ctx, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_FIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun exactAlarmsAllowed(): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }
}
