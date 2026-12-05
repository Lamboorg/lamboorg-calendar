package com.lamboorg.calendar.ui

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

object Fmt {
    val zone: ZoneId get() = ZoneId.systemDefault()
    private val time: DateTimeFormatter get() = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    private val medium: DateTimeFormatter get() = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

    fun time(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).format(time)
    fun time(t: java.time.LocalTime): String = t.format(time)
    fun date(d: LocalDate): String = d.format(medium)

    fun dayHeader(d: LocalDate, today: LocalDate = LocalDate.now()): String {
        val rel = when (d) {
            today -> "Today · "
            today.plusDays(1) -> "Tomorrow · "
            today.minusDays(1) -> "Yesterday · "
            else -> ""
        }
        return rel + d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()) + ", " +
            d.format(DateTimeFormatter.ofPattern("d MMMM", Locale.getDefault()))
    }

    fun monthTitle(year: Int, month: Int): String =
        LocalDate.of(year, month, 1).month.getDisplayName(TextStyle.FULL, Locale.getDefault()).uppercase() + " " + year

    fun weekdayShort(d: java.time.DayOfWeek): String = d.getDisplayName(TextStyle.NARROW, Locale.getDefault())

    /** "Today 17:00", "Tomorrow", "Fri 12 Dec 09:00" */
    fun relative(ms: Long, withTime: Boolean): String {
        val dt = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)
        val today = LocalDate.now(zone)
        val d = dt.toLocalDate()
        val day = when (d) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            today.minusDays(1) -> "Yesterday"
            else -> if (d.year == today.year) d.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))
            else d.format(medium)
        }
        return if (withTime) day + " " + dt.toLocalTime().format(time) else day
    }

    fun reminderLabel(min: Int, allDay: Boolean): String = when {
        allDay && min < 0 -> "On the day at " + time(java.time.LocalTime.MIDNIGHT.plusMinutes((-min).toLong()))
        allDay && min > 0 && min % 1440 != 0 -> {
            val days = min / 1440 + 1
            val t = java.time.LocalTime.MIDNIGHT.minusMinutes((min % 1440).toLong())
            (if (days == 1) "Day before" else "$days days before") + " at " + time(t)
        }
        min == 0 -> "At start"
        min % 10080 == 0 -> "${min / 10080} week${if (min / 10080 > 1) "s" else ""} before"
        min % 1440 == 0 -> "${min / 1440} day${if (min / 1440 > 1) "s" else ""} before"
        min % 60 == 0 -> "${min / 60} h before"
        else -> "$min min before"
    }

    fun ago(ms: Long): String {
        if (ms <= 0) return "never"
        val s = (System.currentTimeMillis() - ms) / 1000
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60} min ago"
            s < 86400 -> "${s / 3600} h ago"
            else -> "${s / 86400} d ago"
        }
    }
}
