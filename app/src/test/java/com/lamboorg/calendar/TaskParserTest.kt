package com.lamboorg.calendar

import com.lamboorg.calendar.speech.TaskParser
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class TaskParserTest {
    private val now = LocalDateTime.of(2026, 12, 5, 10, 0) // Saturday

    private fun check(input: String, title: String, date: LocalDate?, time: LocalTime?) {
        val p = TaskParser.parse(input, now)
        assertEquals("title of '$input'", title, p.title)
        assertEquals("date of '$input'", date, p.date)
        assertEquals("time of '$input'", time, p.time)
    }

    @Test fun english() {
        check("remind me to call mom tomorrow at 5pm", "Call mom", LocalDate.of(2026, 12, 6), LocalTime.of(17, 0))
        check("buy milk on friday at ten thirty a m", "Buy milk", LocalDate.of(2026, 12, 11), LocalTime.of(10, 30))
        check("dentist next tuesday 3:30 pm", "Dentist", LocalDate.of(2026, 12, 8), LocalTime.of(15, 30))
        check("in 2 hours take meds", "Take meds", LocalDate.of(2026, 12, 5), LocalTime.of(12, 0))
        check("meeting on december 12 at 14:00", "Meeting", LocalDate.of(2026, 12, 12), LocalTime.of(14, 0))
        check("pay rent on the 28th", "Pay rent", LocalDate.of(2026, 12, 28), null)
        check("gym tonight", "Gym", LocalDate.of(2026, 12, 5), LocalTime.of(20, 0))
        check("call dad at 6", "Call dad", LocalDate.of(2026, 12, 5), LocalTime.of(18, 0))
        check("five thirty p m tomorrow submit report", "Submit report", LocalDate.of(2026, 12, 6), LocalTime.of(17, 30))
        check("water the plants", "Water the plants", null, null)
        check("standup at 9am", "Standup", LocalDate.of(2026, 12, 6), LocalTime.of(9, 0)) // 9am already passed today
    }

    @Test fun japanese() {
        check("明日の午後3時に歯医者", "歯医者", LocalDate.of(2026, 12, 6), LocalTime.of(15, 0))
        check("金曜日の10時に牛乳を買う", "牛乳を買う", LocalDate.of(2026, 12, 11), LocalTime.of(10, 0))
        check("来週の月曜日 会議", "会議", LocalDate.of(2026, 12, 7), null)
        check("3時間後に薬を飲む", "薬を飲む", LocalDate.of(2026, 12, 5), LocalTime.of(13, 0))
        check("12月12日14時に打ち合わせ", "打ち合わせ", LocalDate.of(2026, 12, 12), LocalTime.of(14, 0))
        check("今日の夜8時にジム", "ジム", LocalDate.of(2026, 12, 5), LocalTime.of(20, 0))
        check("あした 三時半 レポート提出", "レポート提出", LocalDate.of(2026, 12, 6), LocalTime.of(15, 30))
        check("歯医者 明日 3時", "歯医者", LocalDate.of(2026, 12, 6), LocalTime.of(15, 0))
        check("3時間勉強する", "3時間勉強する", null, null)
        check("Zoom会議 明後日 朝9時", "Zoom会議", LocalDate.of(2026, 12, 7), LocalTime.of(9, 0))
    }
}
