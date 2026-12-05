package com.lamboorg.calendar.calendar

import com.lamboorg.calendar.data.db.CalendarEntity
import com.lamboorg.calendar.data.db.EventEntity
import com.lamboorg.calendar.ical.ICal
import com.lamboorg.calendar.ical.Recurrence
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** One occurrence of an event, ready to show. */
data class EventInstance(
    val event: EventEntity,
    val start: Long,
    val end: Long,
    val color: Int,
    val calendarName: String,
) {
    val allDay: Boolean get() = event.allDay
    val key: String get() = "${event.id}@$start"
    val isRecurring: Boolean get() = event.rrule != null && event.recurrenceId == null

    /** Local dates this instance covers. */
    fun startDate(zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(start).atZone(if (allDay) ZoneOffset.UTC else zone).toLocalDate()

    fun endDateInclusive(zone: ZoneId): LocalDate {
        val z = if (allDay) ZoneOffset.UTC else zone
        val endExclusive = Instant.ofEpochMilli(maxOf(end, start)).atZone(z)
        val s = startDate(zone)
        // An event ending exactly at midnight does not cover the next day.
        val last = if (end > start && endExclusive.toLocalTime() == java.time.LocalTime.MIDNIGHT) endExclusive.toLocalDate().minusDays(1) else endExclusive.toLocalDate()
        return if (last.isBefore(s)) s else last
    }

    fun covers(date: LocalDate, zone: ZoneId): Boolean {
        val s = startDate(zone)
        return !date.isBefore(s) && !date.isAfter(endDateInclusive(zone))
    }

    /** Real start moment (all-day events start at local midnight for reminders). */
    fun startMoment(zone: ZoneId): Long =
        if (allDay) startDate(zone).atStartOfDay(zone).toInstant().toEpochMilli() else start
}

object Instances {
    fun zoneOf(id: String): ZoneId = ICal.zoneOf(id, ZoneOffset.UTC)

    /**
     * Expands events into occurrences that touch the local dates [from, to] (inclusive).
     */
    fun expand(
        events: List<EventEntity>,
        calendars: Map<String, CalendarEntity>,
        from: LocalDate,
        to: LocalDate,
        zone: ZoneId,
        includeHidden: Boolean = false,
    ): List<EventInstance> {
        val timedStart = from.atStartOfDay(zone).toInstant()
        val timedEnd = to.plusDays(1).atStartOfDay(zone).toInstant()
        val dayStart = from.atStartOfDay(ZoneOffset.UTC).toInstant()
        val dayEnd = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()
        return expandRange(events, calendars, timedStart, timedEnd, dayStart, dayEnd, includeHidden)
    }

    fun expandRange(
        events: List<EventEntity>,
        calendars: Map<String, CalendarEntity>,
        timedStart: Instant,
        timedEnd: Instant,
        dayStart: Instant = timedStart,
        dayEnd: Instant = timedEnd,
        includeHidden: Boolean = false,
    ): List<EventInstance> {
        val overrides = events.filter { it.recurrenceId != null }
            .groupBy { it.calendarId + "|" + it.uid }
            .mapValues { (_, list) -> list.mapNotNull { it.recurrenceId }.toSet() }
        val out = ArrayList<EventInstance>()
        for (e in events) {
            val cal = calendars[e.calendarId]
            if (cal == null || (!includeHidden && !cal.visible)) continue
            val color = e.color ?: cal.color
            val rs = if (e.allDay) dayStart else timedStart
            val re = if (e.allDay) dayEnd else timedEnd
            val duration = (e.endUtc - e.startUtc).coerceAtLeast(0)
            val rule = if (e.recurrenceId == null) Recurrence.parse(e.rrule) else null
            if (rule != null) {
                val zone = if (e.allDay) ZoneOffset.UTC else zoneOf(e.timeZone)
                val startZ = Instant.ofEpochMilli(e.startUtc).atZone(zone)
                val ex = e.exdates.split(',').mapNotNull { it.trim().toLongOrNull() }.toMutableSet()
                overrides[e.calendarId + "|" + e.uid]?.let { ex.addAll(it) }
                for (occ in Recurrence.expand(startZ, rule, duration, rs, re, ex)) {
                    val s = occ.toEpochMilli()
                    out += EventInstance(e, s, s + duration, color, cal.name)
                }
            } else {
                val overlaps = if (duration == 0L) e.startUtc >= rs.toEpochMilli() && e.startUtc < re.toEpochMilli()
                else e.startUtc < re.toEpochMilli() && e.endUtc > rs.toEpochMilli()
                if (overlaps) out += EventInstance(e, e.startUtc, e.endUtc, color, cal.name)
            }
        }
        out.sortWith(compareBy<EventInstance>({ !it.allDay }, { it.start }, { it.event.title }))
        return out
    }
}
