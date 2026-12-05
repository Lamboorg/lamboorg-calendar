package com.lamboorg.calendar.speech

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/** Result of turning "call mom tomorrow at 5pm" into a task. */
data class ParsedTask(val title: String, val date: LocalDate?, val time: LocalTime?) {
    val hasTime: Boolean get() = time != null
}

/**
 * Small rule-based parser for spoken tasks in English and Japanese.
 * Recognised date/time phrases are cut out of the sentence; what's left is the title.
 */
object TaskParser {

    fun parse(input: String, now: LocalDateTime = LocalDateTime.now()): ParsedTask {
        val text = input.trim()
        if (text.isEmpty()) return ParsedTask("", null, null)
        return if (isJapanese(text)) parseJa(text, now) else parseEn(text, now)
    }

    fun isJapanese(s: String): Boolean = s.any {
        val b = Character.UnicodeBlock.of(it)
        b == Character.UnicodeBlock.HIRAGANA || b == Character.UnicodeBlock.KATAKANA ||
            b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
    }

    private class State(var text: String, val now: LocalDateTime) {
        var date: LocalDate? = null
        var time: LocalTime? = null
        var dateTime: LocalDateTime? = null
        var period: LocalTime? = null

        /** Finds the first match, lets [onMatch] use it, and cuts it out of the text. */
        fun take(regex: Regex, onMatch: (MatchResult) -> Boolean) {
            val m = regex.find(text) ?: return
            if (onMatch(m)) text = (text.substring(0, m.range.first) + " " + text.substring(m.range.last + 1)).replace(Regex("\\s+"), " ").trim()
        }

        fun result(clean: (String) -> String): ParsedTask {
            var d = date
            var t = time
            dateTime?.let { dt -> if (d == null && t == null) { d = dt.toLocalDate(); t = dt.toLocalTime().withSecond(0).withNano(0) } }
            if (t == null && period != null) t = period
            if (t != null && d == null) {
                d = now.toLocalDate()
                if (LocalDateTime.of(d, t).isBefore(now)) d = d!!.plusDays(1)
            }
            return ParsedTask(clean(text), d, t)
        }
    }

    private fun nextWeekday(from: LocalDate, day: DayOfWeek, includeToday: Boolean = true): LocalDate =
        if (includeToday) from.with(TemporalAdjusters.nextOrSame(day)) else from.with(TemporalAdjusters.next(day))

    private fun guessPm(hour: Int): Int = if (hour in 1..6) hour + 12 else hour

    /** A day of month that's in the future: this month or the next one. */
    private fun upcomingDayOfMonth(now: LocalDate, day: Int): LocalDate? {
        for (i in 0..2) {
            val ym = now.withDayOfMonth(1).plusMonths(i.toLong())
            if (day <= ym.lengthOfMonth()) {
                val d = ym.withDayOfMonth(day)
                if (!d.isBefore(now)) return d
            }
        }
        return null
    }

    private fun upcomingMonthDay(now: LocalDate, month: Int, day: Int): LocalDate? = runCatching {
        val d = LocalDate.of(now.year, month, day)
        if (d.isBefore(now)) LocalDate.of(now.year + 1, month, day) else d
    }.getOrNull()

    // =====================================================================================
    // English
    // =====================================================================================

    private val EN_NUMBERS = mapOf(
        "zero" to 0, "oh" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19, "twenty" to 20,
        "thirty" to 30, "forty" to 40, "fifty" to 50,
    )
    private val EN_DAYS = mapOf(
        "monday" to DayOfWeek.MONDAY, "mon" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "tue" to DayOfWeek.TUESDAY,
        "tues" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY, "wed" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "thu" to DayOfWeek.THURSDAY, "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "fri" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sat" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY, "sun" to DayOfWeek.SUNDAY,
    )
    private val EN_MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MONTH_RX = "(january|february|march|april|may|june|july|august|september|october|november|december|jan|feb|mar|apr|jun|jul|aug|sept|sep|oct|nov|dec)"
    private const val DAY_RX = "(monday|tuesday|wednesday|thursday|friday|saturday|sunday)"

    /** "five thirty p m" -> "5 30 pm", "twenty five" -> "25". */
    fun normalizeEn(s: String): String {
        var t = " " + s.lowercase()
            .replace(Regex("[,!?]"), " ")
            .replace(Regex("\\ba\\.?\\s?m\\.?(?=\\s|$)"), "am")
            .replace(Regex("\\bp\\.?\\s?m\\.?(?=\\s|$)"), "pm")
            .replace("o'clock", "oclock").replace("o clock", "oclock") + " "
        val words = t.trim().split(Regex("\\s+")).toMutableList()
        val out = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            val w = words[i]
            val n = EN_NUMBERS[w]
            if (n != null && !(w == "oh" && (i == 0 || EN_NUMBERS[words[i - 1]] == null))) {
                var value = n
                if (n >= 20 && i + 1 < words.size) {
                    val next = EN_NUMBERS[words[i + 1]]
                    if (next != null && next in 1..9) { value += next; i++ }
                }
                if (w == "oh" && i + 1 < words.size) {
                    // "five oh five" -> 5 05
                    val next = EN_NUMBERS[words[i + 1]]
                    if (next != null && next in 1..9) { out += "0$next"; i += 2; continue }
                }
                out += value.toString()
            } else out += w
            i++
        }
        t = out.joinToString(" ")
        return t.replace(Regex("\\b(\\d{1,2}) (\\d{2}) ?(am|pm)\\b"), "$1:$2 $3")
            .replace(Regex("\\b(\\d{1,2})(am|pm)\\b"), "$1 $2")
            .replace(Regex("\\ba half\\b"), "half")
    }

    private fun parseEn(raw: String, now: LocalDateTime): ParsedTask {
        val st = State(normalizeEn(raw), now)
        val today = now.toLocalDate()

        // in 2 hours / in 30 minutes / in an hour / in 3 days
        st.take(Regex("\\bin (\\d+|an?|half an?) (minutes?|mins?|hours?|hrs?|days?|weeks?)\\b")) { m ->
            val q = m.groupValues[1]
            val unit = m.groupValues[2]
            val n = when { q.startsWith("half") -> 0; q == "a" || q == "an" -> 1; else -> q.toInt() }
            st.dateTime = when {
                unit.startsWith("min") -> now.plusMinutes(n.toLong())
                unit.startsWith("h") -> if (q.startsWith("half")) now.plusMinutes(30) else now.plusHours(n.toLong())
                unit.startsWith("d") -> now.plusDays(n.toLong())
                else -> now.plusWeeks(n.toLong())
            }
            true
        }
        // explicit times
        st.take(Regex("\\b(?:at |by |around |@)?(\\d{1,2})(?::(\\d{2}))? ?(am|pm)\\b")) { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h > 12 || min > 59) return@take false
            if (m.groupValues[3] == "pm" && h < 12) h += 12
            if (m.groupValues[3] == "am" && h == 12) h = 0
            st.time = LocalTime.of(h, min); true
        }
        if (st.time == null) st.take(Regex("\\b(?:at |by |around )?(noon|midday|midnight)\\b")) { m ->
            st.time = if (m.groupValues[1] == "midnight") LocalTime.MIDNIGHT else LocalTime.NOON; true
        }
        if (st.time == null) st.take(Regex("\\b(?:at |by |around )?half past (\\d{1,2})\\b")) { m ->
            st.time = LocalTime.of(guessPm(m.groupValues[1].toInt()) % 24, 30); true
        }
        if (st.time == null) st.take(Regex("\\b(?:at |by |around )?quarter (past|to) (\\d{1,2})\\b")) { m ->
            val h = guessPm(m.groupValues[2].toInt()) % 24
            st.time = if (m.groupValues[1] == "past") LocalTime.of(h, 15) else LocalTime.of((h + 23) % 24, 45); true
        }
        if (st.time == null) st.take(Regex("\\b(?:at |by |around )(\\d{1,2})(?::(\\d{2}))?(?: oclock)?\\b")) { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h > 23 || min > 59) return@take false
            st.time = LocalTime.of(if (m.groupValues[2].isEmpty() && h <= 12) guessPm(h) % 24 else h, min); true
        }
        if (st.time == null) st.take(Regex("\\b(\\d{1,2}):(\\d{2})\\b")) { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            if (h > 23 || min > 59) return@take false
            st.time = LocalTime.of(h, min); true
        }
        if (st.time == null) st.take(Regex("\\b(\\d{1,2}) oclock\\b")) { m ->
            st.time = LocalTime.of(guessPm(m.groupValues[1].toInt()) % 24, 0); true
        }

        // days
        st.take(Regex("\\b(?:on )?(?:the )?day after tomorrow\\b")) { st.date = today.plusDays(2); true }
        st.take(Regex("\\b(today|tonight|tomorrow|tmrw|tmr)\\b")) { m ->
            st.date = if (m.groupValues[1].startsWith("t") && m.groupValues[1] != "today" && m.groupValues[1] != "tonight") today.plusDays(1) else today
            if (m.groupValues[1] == "tonight") st.period = LocalTime.of(20, 0)
            true
        }
        st.take(Regex("\\b(?:on )?(next|this|coming)? ?$DAY_RX\\b")) { m ->
            val day = EN_DAYS[m.groupValues[2]] ?: return@take false
            st.date = when (m.groupValues[1]) {
                "next" -> nextWeekday(today, day, includeToday = false)
                else -> nextWeekday(today, day, includeToday = true)
            }
            true
        }
        st.take(Regex("\\bnext week\\b")) { st.date = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)); true }
        // dates: "december 12", "12th of december", "the 12th", "12/24"
        st.take(Regex("\\b(?:on )?$MONTH_RX (\\d{1,2})(?:st|nd|rd|th)?\\b")) { m ->
            val month = EN_MONTHS.indexOf(m.groupValues[1].take(3)) + 1
            st.date = upcomingMonthDay(today, month, m.groupValues[2].toInt()); st.date != null
        }
        st.take(Regex("\\b(?:on )?(?:the )?(\\d{1,2})(?:st|nd|rd|th)? (?:of )?$MONTH_RX\\b")) { m ->
            val month = EN_MONTHS.indexOf(m.groupValues[2].take(3)) + 1
            st.date = upcomingMonthDay(today, month, m.groupValues[1].toInt()); st.date != null
        }
        st.take(Regex("\\b(?:on )?(\\d{1,2})/(\\d{1,2})\\b")) { m ->
            st.date = upcomingMonthDay(today, m.groupValues[1].toInt(), m.groupValues[2].toInt()); st.date != null
        }
        st.take(Regex("\\b(?:on )?the (\\d{1,2})(?:st|nd|rd|th)\\b")) { m ->
            st.date = upcomingDayOfMonth(today, m.groupValues[1].toInt()); st.date != null
        }
        // parts of the day
        st.take(Regex("\\b(?:in the |this )?(morning|afternoon|evening|night)\\b")) { m ->
            st.period = when (m.groupValues[1]) {
                "morning" -> LocalTime.of(9, 0)
                "afternoon" -> LocalTime.of(15, 0)
                "evening" -> LocalTime.of(19, 0)
                else -> LocalTime.of(20, 0)
            }
            true
        }
        return st.result { cleanEn(it) }
    }

    private fun cleanEn(s: String): String {
        var t = " $s "
        val prefixes = listOf(
            "hey", "ok", "okay", "please", "can you", "could you", "remind me to", "remind me", "remember to", "i need to",
            "i have to", "i've got to", "ive got to", "i gotta", "don't forget to", "dont forget to", "add a task to", "add task to",
            "add a task", "add task", "new task", "to do", "todo", "task",
        )
        var changed = true
        while (changed) {
            changed = false
            val trimmed = t.trim()
            for (p in prefixes) {
                if (trimmed == p || trimmed.startsWith("$p ")) { t = " " + trimmed.removePrefix(p) + " "; changed = true; break }
            }
        }
        t = t.trim()
        val dangling = Regex("(^|\\s)(at|on|by|for|the|in|to|and|please)$")
        while (dangling.containsMatchIn(t)) t = t.replace(dangling, "").trim()
        t = t.replace(Regex("\\s+"), " ").trim().trimEnd('.', ',')
        return t.replaceFirstChar { it.uppercase() }
    }

    // =====================================================================================
    // Japanese
    // =====================================================================================

    private val KANJI_DIGITS = mapOf('〇' to 0, '零' to 0, '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
    private val JA_DAYS = mapOf('月' to DayOfWeek.MONDAY, '火' to DayOfWeek.TUESDAY, '水' to DayOfWeek.WEDNESDAY, '木' to DayOfWeek.THURSDAY, '金' to DayOfWeek.FRIDAY, '土' to DayOfWeek.SATURDAY, '日' to DayOfWeek.SUNDAY)
    private const val JA_TAIL = "(?:の|に|までに|まで|から|は|、|,)?"

    private fun kanjiNumber(s: String): Int? {
        if (s.isEmpty()) return null
        if (s.all { it.isDigit() }) return s.toInt()
        var total = 0
        var current = 0
        for (ch in s) {
            when {
                ch == '十' -> { total += (if (current == 0) 1 else current) * 10; current = 0 }
                ch == '百' -> { total += (if (current == 0) 1 else current) * 100; current = 0 }
                KANJI_DIGITS[ch] != null -> current = current * 10 + KANJI_DIGITS.getValue(ch)
                else -> return null
            }
        }
        return total + current
    }

    fun normalizeJa(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            sb.append(
                when (ch) {
                    in '０'..'９' -> '0' + (ch - '０')
                    '：' -> ':'
                    '　' -> ' '
                    else -> ch
                },
            )
        }
        // Speech engines put spaces between words in Japanese; drop them.
        var t = sb.toString().replace(Regex("(?<=[^A-Za-z0-9])\\s+|\\s+(?=[^A-Za-z0-9])"), "")
        // Kanji numerals in front of counters: 三時 -> 3時, 十五分 -> 15分
        t = Regex("([〇零一二三四五六七八九十百]+)(?=時|分|日|月|週|年|ヶ月|か月|カ月)").replace(t) { m ->
            kanjiNumber(m.value)?.toString() ?: m.value
        }
        return t
    }

    private fun parseJa(raw: String, now: LocalDateTime): ParsedTask {
        val st = State(normalizeJa(raw), now)
        val today = now.toLocalDate()

        // N分後 / N時間後 / N日後 / N週間後
        st.take(Regex("(\\d+)(分|時間半|時間|日|週間)後$JA_TAIL")) { m ->
            val n = m.groupValues[1].toLong()
            st.dateTime = when (m.groupValues[2]) {
                "分" -> now.plusMinutes(n)
                "時間" -> now.plusHours(n)
                "時間半" -> now.plusHours(n).plusMinutes(30)
                "日" -> now.plusDays(n)
                else -> now.plusWeeks(n)
            }
            true
        }
        // dates
        st.take(Regex("(\\d{1,2})月(\\d{1,2})日$JA_TAIL")) { m ->
            st.date = upcomingMonthDay(today, m.groupValues[1].toInt(), m.groupValues[2].toInt()); st.date != null
        }
        st.take(Regex("(\\d{1,2})/(\\d{1,2})$JA_TAIL")) { m ->
            st.date = upcomingMonthDay(today, m.groupValues[1].toInt(), m.groupValues[2].toInt()); st.date != null
        }
        st.take(Regex("(明後日|あさって)$JA_TAIL")) { st.date = today.plusDays(2); true }
        st.take(Regex("(今日|きょう|本日|明日|あした|あす|今夜|今晩|こんや)$JA_TAIL")) { m ->
            st.date = when (m.groupValues[1]) {
                "明日", "あした", "あす" -> today.plusDays(1)
                else -> today
            }
            if (m.groupValues[1] in setOf("今夜", "今晩", "こんや")) st.period = LocalTime.of(20, 0)
            true
        }
        st.take(Regex("(再来週|来週|今週)?の?([月火水木金土日])曜日?$JA_TAIL")) { m ->
            val day = JA_DAYS[m.groupValues[2][0]] ?: return@take false
            val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            st.date = when (m.groupValues[1]) {
                "来週" -> weekStart.plusWeeks(1).with(TemporalAdjusters.nextOrSame(day))
                "再来週" -> weekStart.plusWeeks(2).with(TemporalAdjusters.nextOrSame(day))
                "今週" -> weekStart.with(TemporalAdjusters.nextOrSame(day))
                else -> nextWeekday(today, day, includeToday = true)
            }
            true
        }
        st.take(Regex("(再来週|来週)$JA_TAIL")) { m ->
            val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            st.date = weekStart.plusWeeks(if (m.groupValues[1] == "来週") 1 else 2); true
        }
        st.take(Regex("(\\d{1,2})日$JA_TAIL")) { m ->
            st.date = upcomingDayOfMonth(today, m.groupValues[1].toInt()); st.date != null
        }
        // times
        st.take(Regex("(午前|午後|朝の?|夜の?|夕方の?|晩の?|昼の?)?(\\d{1,2})時(?!間)(半|(\\d{1,2})分)?(頃|ごろ)?$JA_TAIL")) { m ->
            var h = m.groupValues[2].toInt()
            val min = when {
                m.groupValues[3] == "半" -> 30
                m.groupValues[4].isNotEmpty() -> m.groupValues[4].toInt()
                else -> 0
            }
            val marker = m.groupValues[1].removeSuffix("の")
            if (h > 24 || min > 59) return@take false
            h = when (marker) {
                "午後", "夜", "夕方", "晩" -> if (h < 12) h + 12 else h
                "午前", "朝" -> if (h == 12) 0 else h
                "昼" -> if (h < 6) h + 12 else h
                else -> if (h == 24) 0 else guessPm(h)
            }
            st.time = LocalTime.of(h % 24, min); true
        }
        if (st.time == null) st.take(Regex("(\\d{1,2}):(\\d{2})$JA_TAIL")) { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            if (h > 23 || min > 59) return@take false
            st.time = LocalTime.of(h, min); true
        }
        if (st.time == null) st.take(Regex("(正午|お昼)$JA_TAIL")) { st.time = LocalTime.NOON; true }
        st.take(Regex("(朝|午前中|午後|夕方|夜|晩)$JA_TAIL")) { m ->
            st.period = when (m.groupValues[1]) {
                "朝", "午前中" -> LocalTime.of(9, 0)
                "午後" -> LocalTime.of(15, 0)
                "夕方" -> LocalTime.of(17, 0)
                else -> LocalTime.of(20, 0)
            }
            true
        }
        return st.result { cleanJa(it) }
    }

    private fun cleanJa(s: String): String {
        var t = s.replace(" ", "")
        val suffixes = listOf(
            "ってリマインドしてください", "ってリマインドして", "とリマインドしてください", "とリマインドして", "をリマインドしてください",
            "をリマインドして", "リマインドしてください", "リマインドして", "リマインド", "と教えてください", "って教えて", "と教えて",
            "を追加して", "を追加", "って", "ください", "。",
        )
        val prefixes = listOf("リマインダー", "リマインド", "タスク追加", "タスク", "やること", "、")
        var changed = true
        while (changed) {
            changed = false
            for (x in suffixes) if (t.endsWith(x) && t.length > x.length) { t = t.removeSuffix(x); changed = true }
            for (x in prefixes) if (t.startsWith(x) && t.length > x.length) { t = t.removePrefix(x); changed = true }
            for (x in listOf("に", "の", "、")) if (t.endsWith(x) && t.length > 1) { t = t.removeSuffix(x); changed = true }
        }
        return t.trim()
    }
}
