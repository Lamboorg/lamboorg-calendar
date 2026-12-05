package com.lamboorg.calendar.ical

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

enum class Freq { DAILY, WEEKLY, MONTHLY, YEARLY }

/** BYDAY entry, e.g. "2TU" (second Tuesday) or "-1FR" (last Friday); ordinal 0 = every. */
data class WeekdayNum(val ordinal: Int, val day: DayOfWeek)

data class RRule(
    val freq: Freq,
    val interval: Int = 1,
    val count: Int? = null,
    /** UNTIL as written: a date (all-day rules) or an instant. */
    val untilDate: LocalDate? = null,
    val untilInstant: Instant? = null,
    val byDay: List<WeekdayNum> = emptyList(),
    val byMonthDay: List<Int> = emptyList(),
    val byMonth: List<Int> = emptyList(),
    val bySetPos: List<Int> = emptyList(),
    val wkst: DayOfWeek = DayOfWeek.MONDAY,
)

object Recurrence {
    private val DAYS = mapOf(
        "MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY,
        "TH" to DayOfWeek.THURSDAY, "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY,
    )
    private val DAY_CODES = DAYS.entries.associate { (k, v) -> v to k }
    private val UTC_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    fun parse(text: String?): RRule? {
        if (text.isNullOrBlank()) return null
        val parts = text.removePrefix("RRULE:").split(';').mapNotNull {
            val kv = it.split('=', limit = 2)
            if (kv.size == 2) kv[0].trim().uppercase() to kv[1].trim() else null
        }.toMap()
        val freq = runCatching { Freq.valueOf(parts["FREQ"]!!.uppercase()) }.getOrNull() ?: return null
        var untilDate: LocalDate? = null
        var untilInstant: Instant? = null
        parts["UNTIL"]?.let { u ->
            runCatching {
                if (u.length == 8) untilDate = LocalDate.parse(u, DateTimeFormatter.BASIC_ISO_DATE)
                else if (u.endsWith("Z")) untilInstant = LocalDateTime.parse(u.dropLast(1), UTC_FMT).toInstant(ZoneOffset.UTC)
                else untilInstant = LocalDateTime.parse(u.take(15), UTC_FMT).toInstant(ZoneOffset.UTC)
            }
        }
        return RRule(
            freq = freq,
            interval = parts["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1,
            count = parts["COUNT"]?.toIntOrNull(),
            untilDate = untilDate,
            untilInstant = untilInstant,
            byDay = parts["BYDAY"]?.split(',')?.mapNotNull { parseWeekdayNum(it.trim().uppercase()) }.orEmpty(),
            byMonthDay = parts["BYMONTHDAY"]?.split(',')?.mapNotNull { it.trim().toIntOrNull() }.orEmpty(),
            byMonth = parts["BYMONTH"]?.split(',')?.mapNotNull { it.trim().toIntOrNull() }.orEmpty(),
            bySetPos = parts["BYSETPOS"]?.split(',')?.mapNotNull { it.trim().toIntOrNull() }.orEmpty(),
            wkst = parts["WKST"]?.let { DAYS[it.uppercase()] } ?: DayOfWeek.MONDAY,
        )
    }

    private fun parseWeekdayNum(s: String): WeekdayNum? {
        if (s.length < 2) return null
        val day = DAYS[s.takeLast(2)] ?: return null
        val num = s.dropLast(2)
        return WeekdayNum(if (num.isEmpty() || num == "+") 0 else num.removePrefix("+").toIntOrNull() ?: return null, day)
    }

    fun format(r: RRule): String = buildList {
        add("FREQ=${r.freq}")
        if (r.interval > 1) add("INTERVAL=${r.interval}")
        r.count?.let { add("COUNT=$it") }
        r.untilDate?.let { add("UNTIL=${it.format(DateTimeFormatter.BASIC_ISO_DATE)}") }
        r.untilInstant?.let { add("UNTIL=${LocalDateTime.ofInstant(it, ZoneOffset.UTC).format(UTC_FMT)}Z") }
        if (r.byDay.isNotEmpty()) add("BYDAY=" + r.byDay.joinToString(",") { (if (it.ordinal != 0) it.ordinal.toString() else "") + DAY_CODES[it.day] })
        if (r.byMonthDay.isNotEmpty()) add("BYMONTHDAY=" + r.byMonthDay.joinToString(","))
        if (r.byMonth.isNotEmpty()) add("BYMONTH=" + r.byMonth.joinToString(","))
        if (r.bySetPos.isNotEmpty()) add("BYSETPOS=" + r.bySetPos.joinToString(","))
        if (r.wkst != DayOfWeek.MONDAY) add("WKST=${DAY_CODES[r.wkst]}")
    }.joinToString(";")

    /**
     * Occurrence start instants of a recurring event that overlap [rangeStart, rangeEnd).
     * [start] is DTSTART in the event's own zone (UTC midnight for all-day events),
     * so wall-clock time is kept across DST changes.
     */
    fun expand(
        start: ZonedDateTime,
        rule: RRule,
        durationMs: Long,
        rangeStart: Instant,
        rangeEnd: Instant,
        exdates: Set<Long> = emptySet(),
        limit: Int = 2000,
    ): List<Instant> {
        val out = ArrayList<Instant>()
        val zone = start.zone
        val time = start.toLocalTime()
        val startDate = start.toLocalDate()
        val firstPeriod = periodStart(startDate, rule)
        var produced = 0
        var period = 0L
        val rangeStartWithDuration = rangeStart.minusMillis(durationMs.coerceAtLeast(0))
        while (period < 100_000) {
            val ps = advance(firstPeriod, rule, period * rule.interval)
            period++
            // Stop once a whole period begins after the range (unless COUNT forces us to keep counting — it doesn't).
            if (ps.atStartOfDay(zone).toInstant().isAfter(rangeEnd.plus(1, ChronoUnit.DAYS))) break
            val candidates = candidates(ps, rule, startDate)
            for (d in candidates) {
                if (d.isBefore(startDate)) continue
                val occ = ZonedDateTime.of(d, time, zone).toInstant()
                if (rule.untilDate != null && d.isAfter(rule.untilDate)) return out
                if (rule.untilInstant != null && occ.isAfter(rule.untilInstant)) return out
                produced++
                if (rule.count != null && produced > rule.count) return out
                if (!occ.isBefore(rangeEnd)) return out
                if (occ.isAfter(rangeStartWithDuration) || occ == rangeStartWithDuration) {
                    val overlaps = occ.toEpochMilli() + durationMs > rangeStart.toEpochMilli() || (durationMs == 0L && !occ.isBefore(rangeStart))
                    if (overlaps && occ.toEpochMilli() !in exdates) {
                        out += occ
                        if (out.size >= limit) return out
                    }
                }
            }
        }
        return out
    }

    /** First day of the period that contains [d]. */
    private fun periodStart(d: LocalDate, r: RRule): LocalDate = when (r.freq) {
        Freq.DAILY -> d
        Freq.WEEKLY -> d.with(TemporalAdjusters.previousOrSame(r.wkst))
        Freq.MONTHLY -> d.withDayOfMonth(1)
        Freq.YEARLY -> d.withDayOfYear(1)
    }

    private fun advance(first: LocalDate, r: RRule, steps: Long): LocalDate = when (r.freq) {
        Freq.DAILY -> first.plusDays(steps)
        Freq.WEEKLY -> first.plusWeeks(steps)
        Freq.MONTHLY -> first.plusMonths(steps)
        Freq.YEARLY -> first.plusYears(steps)
    }

    private fun candidates(ps: LocalDate, r: RRule, dtstart: LocalDate): List<LocalDate> {
        var days: List<LocalDate> = when (r.freq) {
            Freq.DAILY -> listOf(ps)
            Freq.WEEKLY -> {
                val wanted = if (r.byDay.isEmpty()) setOf(dtstart.dayOfWeek) else r.byDay.map { it.day }.toSet()
                (0L until 7L).map { ps.plusDays(it) }.filter { it.dayOfWeek in wanted }
            }
            Freq.MONTHLY -> monthDays(YearMonth.from(ps), r, dtstart)
            Freq.YEARLY -> {
                val months = if (r.byMonth.isNotEmpty()) r.byMonth else null
                when {
                    months != null -> months.sorted().flatMap { m -> monthDays(YearMonth.of(ps.year, m), r, dtstart) }
                    r.byDay.isNotEmpty() && r.byMonthDay.isEmpty() -> yearWeekdays(ps.year, r)
                    r.byMonthDay.isNotEmpty() -> monthDays(YearMonth.of(ps.year, dtstart.monthValue), r, dtstart)
                    else -> listOfNotNull(safeDate(ps.year, dtstart.monthValue, dtstart.dayOfMonth))
                }
            }
        }
        if (r.freq == Freq.DAILY || r.freq == Freq.WEEKLY) {
            if (r.byMonth.isNotEmpty()) days = days.filter { it.monthValue in r.byMonth }
            if (r.freq == Freq.DAILY && r.byDay.isNotEmpty()) days = days.filter { d -> r.byDay.any { it.day == d.dayOfWeek } }
            if (r.byMonthDay.isNotEmpty()) days = days.filter { d -> r.byMonthDay.any { md -> matchesMonthDay(d, md) } }
        }
        days = days.distinct().sorted()
        if (r.bySetPos.isNotEmpty() && days.isNotEmpty()) {
            days = r.bySetPos.mapNotNull { p ->
                val idx = if (p > 0) p - 1 else days.size + p
                days.getOrNull(idx)
            }.distinct().sorted()
        }
        return days
    }

    private fun monthDays(ym: YearMonth, r: RRule, dtstart: LocalDate): List<LocalDate> {
        val byDayDates: List<LocalDate>? = if (r.byDay.isNotEmpty()) r.byDay.flatMap { wd -> weekdaysInMonth(ym, wd) } else null
        val byMonthDayDates: List<LocalDate>? = if (r.byMonthDay.isNotEmpty()) {
            r.byMonthDay.mapNotNull { md ->
                val len = ym.lengthOfMonth()
                val day = if (md > 0) md else len + md + 1
                if (day in 1..len) ym.atDay(day) else null
            }
        } else null
        return when {
            byDayDates != null && byMonthDayDates != null -> byDayDates.filter { it in byMonthDayDates }
            byDayDates != null -> byDayDates
            byMonthDayDates != null -> byMonthDayDates
            else -> listOfNotNull(if (dtstart.dayOfMonth <= ym.lengthOfMonth()) ym.atDay(dtstart.dayOfMonth) else null)
        }
    }

    private fun weekdaysInMonth(ym: YearMonth, wd: WeekdayNum): List<LocalDate> {
        val all = (1..ym.lengthOfMonth()).map { ym.atDay(it) }.filter { it.dayOfWeek == wd.day }
        return when {
            wd.ordinal == 0 -> all
            wd.ordinal > 0 -> listOfNotNull(all.getOrNull(wd.ordinal - 1))
            else -> listOfNotNull(all.getOrNull(all.size + wd.ordinal))
        }
    }

    private fun yearWeekdays(year: Int, r: RRule): List<LocalDate> = r.byDay.flatMap { wd ->
        val first = LocalDate.of(year, 1, 1)
        val all = generateSequence(first.with(TemporalAdjusters.nextOrSame(wd.day))) { it.plusWeeks(1) }
            .takeWhile { it.year == year }.toList()
        when {
            wd.ordinal == 0 -> all
            wd.ordinal > 0 -> listOfNotNull(all.getOrNull(wd.ordinal - 1))
            else -> listOfNotNull(all.getOrNull(all.size + wd.ordinal))
        }
    }

    private fun matchesMonthDay(d: LocalDate, md: Int): Boolean {
        val len = d.lengthOfMonth()
        return if (md > 0) d.dayOfMonth == md else d.dayOfMonth == len + md + 1
    }

    private fun safeDate(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate.of(y, m, d) }.getOrNull()

    /** Human summary used in the UI, e.g. "Weekly on Sat, 5 times". */
    fun describe(r: RRule, en: Boolean = true): String {
        val unit = when (r.freq) { Freq.DAILY -> "day"; Freq.WEEKLY -> "week"; Freq.MONTHLY -> "month"; Freq.YEARLY -> "year" }
        val base = if (r.interval == 1) when (r.freq) {
            Freq.DAILY -> "Daily"; Freq.WEEKLY -> "Weekly"; Freq.MONTHLY -> "Monthly"; Freq.YEARLY -> "Yearly"
        } else "Every ${r.interval} ${unit}s"
        val days = if (r.byDay.isNotEmpty()) " on " + r.byDay.joinToString(", ") {
            (when (it.ordinal) { 0 -> ""; -1 -> "last "; 1 -> "1st "; 2 -> "2nd "; 3 -> "3rd "; else -> "${it.ordinal}th " }) +
                it.day.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() }
        } else ""
        val end = when {
            r.count != null -> ", ${r.count} times"
            r.untilDate != null -> ", until ${r.untilDate}"
            r.untilInstant != null -> ", until ${r.untilInstant.atZone(ZoneId.systemDefault()).toLocalDate()}"
            else -> ""
        }
        return base + days + end
    }

    @Suppress("unused")
    private val midnight: LocalTime = LocalTime.MIDNIGHT
}
