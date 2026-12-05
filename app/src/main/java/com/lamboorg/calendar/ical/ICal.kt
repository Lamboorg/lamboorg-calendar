package com.lamboorg.calendar.ical

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** One iCalendar content line: NAME;PARAM=VALUE:value */
data class Prop(val name: String, val params: Map<String, String> = emptyMap(), val value: String) {
    fun param(key: String): String? = params[key.uppercase()]
}

/** A component such as VCALENDAR or VEVENT, keeping unknown properties for round-trips. */
class Component(
    val name: String,
    val props: MutableList<Prop> = mutableListOf(),
    val children: MutableList<Component> = mutableListOf(),
) {
    fun first(key: String): Prop? = props.firstOrNull { it.name == key }
    fun all(key: String): List<Prop> = props.filter { it.name == key }
    fun text(key: String): String? = first(key)?.let { ICal.unescape(it.value) }
    fun set(prop: Prop) {
        val i = props.indexOfFirst { it.name == prop.name }
        props.removeAll { it.name == prop.name }
        if (i in 0..props.size) props.add(i, prop) else props.add(prop)
    }
    fun remove(key: String) { props.removeAll { it.name == key } }
    fun child(key: String): Component? = children.firstOrNull { it.name == key }
}

/** Start or end of an event as written in DTSTART / DTEND / RECURRENCE-ID. */
data class ICalTime(
    val allDay: Boolean,
    val instant: Instant,
    val zone: ZoneId,
    /** True when the value had neither TZID nor a trailing Z. */
    val floating: Boolean = false,
) {
    val date: LocalDate get() = instant.atZone(if (allDay) ZoneOffset.UTC else zone).toLocalDate()
}

object ICal {
    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val LOCAL: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    // ---- text ------------------------------------------------------------

    fun unfold(text: String): List<String> {
        val out = ArrayList<String>()
        for (raw in text.split("\r\n", "\n", "\r")) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && out.isNotEmpty()) {
                out[out.size - 1] = out.last() + raw.substring(1)
            } else if (raw.isNotEmpty()) {
                out += raw
            }
        }
        return out
    }

    fun parseLine(line: String): Prop? {
        var i = 0
        val n = line.length
        while (i < n && line[i] != ';' && line[i] != ':') i++
        if (i == 0 || i >= n) return null
        val name = line.substring(0, i).uppercase()
        val params = LinkedHashMap<String, String>()
        while (i < n && line[i] == ';') {
            i++
            val ks = i
            while (i < n && line[i] != '=' && line[i] != ':' && line[i] != ';') i++
            val key = line.substring(ks, i).uppercase()
            var value = ""
            if (i < n && line[i] == '=') {
                i++
                val sb = StringBuilder()
                while (i < n && line[i] != ';' && line[i] != ':') {
                    if (line[i] == '"') {
                        i++
                        while (i < n && line[i] != '"') { sb.append(line[i]); i++ }
                        if (i < n) i++
                    } else {
                        sb.append(line[i]); i++
                    }
                }
                value = sb.toString()
            }
            if (key.isNotEmpty()) params[key] = value
        }
        if (i >= n || line[i] != ':') return null
        return Prop(name, params, line.substring(i + 1))
    }

    /** Parses all top-level components (normally one VCALENDAR). */
    fun parse(text: String): List<Component> {
        val roots = ArrayList<Component>()
        val stack = ArrayDeque<Component>()
        for (line in unfold(text)) {
            val prop = parseLine(line) ?: continue
            when (prop.name) {
                "BEGIN" -> {
                    val c = Component(prop.value.trim().uppercase())
                    stack.lastOrNull()?.children?.add(c) ?: roots.add(c)
                    stack.addLast(c)
                }
                "END" -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.lastOrNull()?.props?.add(prop)
            }
        }
        return roots
    }

    /** The first VEVENT in a VCALENDAR text, or null. */
    fun firstEvent(text: String): Component? {
        for (root in parse(text)) {
            if (root.name == "VEVENT") return root
            root.child("VEVENT")?.let { return it }
        }
        return null
    }

    fun serialize(c: Component, out: StringBuilder = StringBuilder()): String {
        out.append(fold("BEGIN:${c.name}")).append("\r\n")
        for (p in c.props) out.append(fold(formatProp(p))).append("\r\n")
        for (child in c.children) serialize(child, out)
        out.append(fold("END:${c.name}")).append("\r\n")
        return out.toString()
    }

    /** VCALENDAR wrapper exactly as Proton parts expect, without a trailing newline. */
    fun wrapCalendar(event: Component, prodId: String): String {
        val body = serialize(event).trimEnd('\r', '\n')
        return "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:$prodId\r\n$body\r\nEND:VCALENDAR"
    }

    fun formatProp(p: Prop): String {
        val sb = StringBuilder(p.name)
        for ((k, v) in p.params) {
            sb.append(';').append(k).append('=')
            if (v.any { it == ':' || it == ';' || it == ',' }) sb.append('"').append(v).append('"') else sb.append(v)
        }
        return sb.append(':').append(p.value).toString()
    }

    /** RFC 5545 line folding at 75 octets, never splitting a UTF-8 character. */
    fun fold(line: String): String {
        if (line.toByteArray(Charsets.UTF_8).size <= 75) return line
        val sb = StringBuilder()
        var bytes = 0
        var limit = 75
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val chars = Character.charCount(cp)
            val len = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + len > limit) {
                sb.append("\r\n ")
                bytes = 1
                limit = 75
            }
            sb.append(line, i, i + chars)
            bytes += len
            i += chars
        }
        return sb.toString()
    }

    fun escape(s: String): String = buildString {
        for (ch in s) when (ch) {
            '\\' -> append("\\\\")
            ';' -> append("\\;")
            ',' -> append("\\,")
            '\n' -> append("\\n")
            '\r' -> {}
            else -> append(ch)
        }
    }

    fun unescape(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (val nx = s[i + 1]) {
                    'n', 'N' -> sb.append('\n')
                    else -> sb.append(nx)
                }
                i += 2
            } else {
                sb.append(ch); i++
            }
        }
        return sb.toString()
    }

    // ---- dates -----------------------------------------------------------

    fun zoneOf(tzid: String?, fallback: ZoneId): ZoneId {
        if (tzid.isNullOrBlank()) return fallback
        return runCatching { ZoneId.of(tzid.trim().removePrefix("/")) }.getOrElse { fallback }
    }

    /** Parses one date or date-time value with the zone rules of its property. */
    fun parseTimeValue(value: String, params: Map<String, String>, fallback: ZoneId): ICalTime? {
        val v = value.trim()
        return runCatching {
            if (params["VALUE"] == "DATE" || (v.length == 8 && v.all { it.isDigit() })) {
                val d = LocalDate.parse(v.substring(0, 8), DATE)
                ICalTime(true, d.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC)
            } else if (v.endsWith("Z")) {
                val ldt = LocalDateTime.parse(v.dropLast(1).substring(0, 15), LOCAL)
                ICalTime(false, ldt.toInstant(ZoneOffset.UTC), params["TZID"]?.let { zoneOf(it, fallback) } ?: ZoneOffset.UTC)
            } else {
                val ldt = LocalDateTime.parse(v.substring(0, 15), LOCAL)
                val tz = params["TZID"]
                val zone = zoneOf(tz, fallback)
                ICalTime(false, ldt.atZone(zone).toInstant(), zone, floating = tz == null)
            }
        }.getOrNull()
    }

    fun parseTime(p: Prop?, fallback: ZoneId): ICalTime? = p?.let { parseTimeValue(it.value, it.params, fallback) }

    /** All instants listed in EXDATE / RDATE style properties (comma separated). */
    fun parseTimeList(props: List<Prop>, fallback: ZoneId): List<ICalTime> =
        props.flatMap { p -> p.value.split(',').mapNotNull { parseTimeValue(it, p.params, fallback) } }

    fun formatDate(d: LocalDate): String = d.format(DATE)
    fun formatUtc(i: Instant): String = LocalDateTime.ofInstant(i, ZoneOffset.UTC).format(LOCAL) + "Z"
    fun formatLocal(i: Instant, zone: ZoneId): String = LocalDateTime.ofInstant(i, zone).format(LOCAL)

    /** DTSTART/DTEND/RECURRENCE-ID style property for a time. */
    fun timeProp(name: String, t: ICalTime): Prop = when {
        t.allDay -> Prop(name, mapOf("VALUE" to "DATE"), formatDate(t.date))
        t.zone == ZoneOffset.UTC || t.zone.id == "Z" || t.zone.id == "UTC" -> Prop(name, emptyMap(), formatUtc(t.instant))
        else -> Prop(name, mapOf("TZID" to t.zone.id), formatLocal(t.instant, t.zone))
    }
}
