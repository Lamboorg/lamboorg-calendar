package com.lamboorg.calendar

import com.lamboorg.calendar.ical.ICal
import com.lamboorg.calendar.ical.Recurrence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class ICalTest {
    @Test fun parsesParamsQuotesAndFolding() {
        val text = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:a@b\r\nSUMMARY:Hello\\, world\\nline two\r\nDESCRIPTION:long text that is\r\n  folded\r\nATTENDEE;CN=\"Doe; John\":mailto:j@x\r\nDTSTART;TZID=Europe/Rome:20260310T090000\r\nEND:VEVENT\r\nEND:VCALENDAR"
        val ev = ICal.firstEvent(text)
        assertNotNull(ev)
        assertEquals("Hello, world\nline two", ev!!.text("SUMMARY"))
        assertEquals("long text that is folded", ev.text("DESCRIPTION"))
        assertEquals("Doe; John", ev.first("ATTENDEE")!!.param("CN"))
        val t = ICal.parseTime(ev.first("DTSTART"), ZoneOffset.UTC)!!
        assertEquals(Instant.parse("2026-03-10T08:00:00Z"), t.instant)
        assertEquals("Europe/Rome", t.zone.id)
    }

    @Test fun foldsLongUtf8LinesSafely() {
        val line = "SUMMARY:" + "日本語".repeat(20)
        val folded = ICal.fold(line)
        for (part in folded.split("\r\n")) assertTrue(part.toByteArray().size <= 75)
        assertEquals(line, ICal.unfold(folded).single())
    }

    @Test fun allDayDates() {
        val t = ICal.parseTimeValue("20261224", mapOf("VALUE" to "DATE"), ZoneOffset.UTC)!!
        assertTrue(t.allDay)
        assertEquals(LocalDate.of(2026, 12, 24), t.date)
        assertEquals("DTSTART;VALUE=DATE:20261224", ICal.formatProp(ICal.timeProp("DTSTART", t)))
    }

    private fun expand(rule: String, start: LocalDateTime, zone: ZoneId, from: String, to: String, ex: Set<Long> = emptySet()) =
        Recurrence.expand(start.atZone(zone), Recurrence.parse(rule)!!, 3_600_000, Instant.parse(from), Instant.parse(to), ex)

    @Test fun weeklyByDayWithCount() {
        val r = expand("FREQ=WEEKLY;BYDAY=MO,WE;COUNT=4", LocalDateTime.of(2026, 12, 7, 10, 0), ZoneOffset.UTC, "2026-12-01T00:00:00Z", "2027-02-01T00:00:00Z")
        assertEquals(listOf("2026-12-07", "2026-12-09", "2026-12-14", "2026-12-16"), r.map { it.atZone(ZoneOffset.UTC).toLocalDate().toString() })
    }

    @Test fun monthlyLastFridayUntil() {
        val r = expand("FREQ=MONTHLY;BYDAY=-1FR;UNTIL=20270301T000000Z", LocalDateTime.of(2026, 12, 25, 18, 0), ZoneOffset.UTC, "2026-12-01T00:00:00Z", "2027-12-01T00:00:00Z")
        assertEquals(listOf("2026-12-25", "2027-01-29", "2027-02-26"), r.map { it.atZone(ZoneOffset.UTC).toLocalDate().toString() })
    }

    @Test fun keepsWallClockAcrossDst() {
        val rome = ZoneId.of("Europe/Rome")
        val r = expand("FREQ=DAILY", LocalDateTime.of(2027, 3, 26, 9, 0), rome, "2027-03-26T00:00:00Z", "2027-03-30T00:00:00Z")
        assertEquals(4, r.size)
        assertTrue(r.all { it.atZone(rome).hour == 9 })
    }

    @Test fun exdatesAndRangeStart() {
        val start = LocalDateTime.of(2026, 1, 1, 8, 0)
        val skip = start.plusDays(2).toInstant(ZoneOffset.UTC).toEpochMilli()
        val r = expand("FREQ=DAILY;COUNT=5", start, ZoneOffset.UTC, "2026-01-02T00:00:00Z", "2026-02-01T00:00:00Z", setOf(skip))
        assertEquals(listOf(2, 4, 5), r.map { it.atZone(ZoneOffset.UTC).dayOfMonth })
    }

    @Test fun yearlyAndMonthlyDefaults() {
        val y = expand("FREQ=YEARLY", LocalDateTime.of(2024, 2, 29, 12, 0), ZoneOffset.UTC, "2024-01-01T00:00:00Z", "2029-01-01T00:00:00Z")
        assertEquals(listOf(2024, 2028), y.map { it.atZone(ZoneOffset.UTC).year })
        val m = expand("FREQ=MONTHLY", LocalDateTime.of(2026, 1, 31, 12, 0), ZoneOffset.UTC, "2026-01-01T00:00:00Z", "2026-06-01T00:00:00Z")
        assertEquals(listOf(1, 3, 5), m.map { it.atZone(ZoneOffset.UTC).monthValue })
    }

    @Test fun ruleRoundTrip() {
        val s = "FREQ=WEEKLY;INTERVAL=2;COUNT=10;BYDAY=TU,TH"
        assertEquals(s, Recurrence.format(Recurrence.parse(s)!!))
    }
}
