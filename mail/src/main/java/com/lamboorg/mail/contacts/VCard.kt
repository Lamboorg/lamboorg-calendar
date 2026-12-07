package com.lamboorg.mail.contacts

/** One vCard line: optional group ("ITEM1"), name ("EMAIL"), raw parameters ("TYPE=work"), raw value. */
data class VProp(val group: String?, val name: String, val params: List<String>, val value: String) {
    fun param(key: String): String? = params.firstOrNull { it.substringBefore('=').equals(key, true) }?.substringAfter('=', "")
    val types: List<String>
        get() = params.flatMap { p ->
            val k = p.substringBefore('=')
            when {
                k.equals("TYPE", true) -> p.substringAfter('=').trim('"').split(',')
                !p.contains('=') -> listOf(p) // vCard 2.1 style: ;HOME;WORK
                else -> emptyList()
            }
        }.map { it.lowercase() }

    fun line(): String = buildString {
        if (!group.isNullOrBlank()) append(group).append('.')
        append(name)
        for (p in params) append(';').append(p)
        append(':').append(value)
    }
}

/** Just enough vCard to round-trip Proton contacts without losing fields we don't edit. */
object VCard {
    fun parse(text: String): List<VProp> {
        val unfolded = ArrayList<String>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && unfolded.isNotEmpty()) {
                unfolded[unfolded.lastIndex] = unfolded.last() + raw.substring(1)
            } else if (raw.isNotEmpty()) unfolded += raw
        }
        return unfolded.mapNotNull { l ->
            val colon = indexOfUnquoted(l, ':')
            if (colon <= 0) return@mapNotNull null
            val head = l.substring(0, colon)
            val value = l.substring(colon + 1)
            val parts = splitUnquoted(head, ';')
            val nameWithGroup = parts.first()
            val group = nameWithGroup.substringBefore('.', "").ifEmpty { null }
            val name = nameWithGroup.substringAfter('.').uppercase()
            if (name == "BEGIN" || name == "END") return@mapNotNull null
            VProp(group, name, parts.drop(1), value)
        }
    }

    fun build(props: List<VProp>): String = buildString {
        append("BEGIN:VCARD\r\n")
        for (p in props) append(fold(p.line())).append("\r\n")
        append("END:VCARD")
    }

    /** Lines of at most 75 octets, continuation lines start with a space. */
    private fun fold(line: String): String {
        val bytes = line.toByteArray(Charsets.UTF_8)
        if (bytes.size <= 75) return line
        val out = StringBuilder()
        var count = 0
        var first = true
        for (ch in line) {
            val n = ch.toString().toByteArray(Charsets.UTF_8).size
            if (count + n > (if (first) 75 else 74)) {
                out.append("\r\n ")
                count = 0
                first = false
            }
            out.append(ch)
            count += n
        }
        return out.toString()
    }

    fun escape(v: String): String = v.replace("\\", "\\\\").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")

    fun unescape(v: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                when (val n = v[i + 1]) {
                    'n', 'N' -> sb.append('\n')
                    else -> sb.append(n)
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    /** Splits a structured value (N, ADR) on unescaped semicolons. */
    fun components(v: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) { sb.append(c).append(v[i + 1]); i += 2; continue }
            if (c == ';') { out += unescape(sb.toString()); sb.clear() } else sb.append(c)
            i++
        }
        out += unescape(sb.toString())
        return out
    }

    private fun indexOfUnquoted(s: String, ch: Char): Int {
        var q = false
        for ((i, c) in s.withIndex()) {
            if (c == '"') q = !q
            if (c == ch && !q) return i
        }
        return -1
    }

    private fun splitUnquoted(s: String, ch: Char): List<String> {
        val out = ArrayList<String>()
        var q = false
        val sb = StringBuilder()
        for (c in s) {
            if (c == '"') q = !q
            if (c == ch && !q) { out += sb.toString(); sb.clear() } else sb.append(c)
        }
        out += sb.toString()
        return out
    }
}
