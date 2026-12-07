package com.lamboorg.mail.core

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset
import java.util.Properties
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.ContentType
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility

/** Splits a MIME message (PGP/MIME bodies, IMAP mail) into body text and attachments. */
object MimeParts {
    class Content(val html: String?, val plain: String?, val attachments: List<AttachmentInfo>)

    private val session: Session by lazy { Session.getInstance(Properties()) }

    fun parse(raw: ByteArray, dir: File): Content = parse(MimeMessage(session, ByteArrayInputStream(raw)), dir)

    fun parse(msg: Part, dir: File): Content {
        var html: String? = null
        var plain: String? = null
        val atts = ArrayList<AttachmentInfo>()
        var index = 0

        fun saveAttachment(p: Part) {
            val i = index++
            val name = runCatching { p.fileName?.let { MimeUtility.decodeText(it) } }.getOrNull()
                ?: if (p.isMimeType("message/rfc822")) "message-$i.eml" else "attachment-$i"
            val bytes = p.inputStream.use { it.readBytes() }
            dir.mkdirs()
            val safe = name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").take(80)
            val file = File(dir, "$i-$safe")
            file.writeBytes(bytes)
            val cid = (p.getHeader("Content-ID")?.firstOrNull())?.trim()?.removePrefix("<")?.removeSuffix(">")
            val inline = (p.disposition?.equals(Part.INLINE, true) == true || p.disposition == null) && cid != null
            atts += AttachmentInfo(
                id = "part-$i",
                name = name,
                size = bytes.size.toLong(),
                mimeType = runCatching { ContentType(p.contentType).baseType.lowercase() }.getOrDefault("application/octet-stream"),
                inline = inline,
                contentId = cid,
                localPath = file.absolutePath,
            )
        }

        fun walk(p: Part) {
            val disposition = p.disposition?.lowercase()
            when {
                p.isMimeType("multipart/*") -> {
                    val mp = p.content as? Multipart ?: return
                    for (i in 0 until mp.count) walk(mp.getBodyPart(i))
                }
                disposition == Part.ATTACHMENT -> saveAttachment(p)
                p.isMimeType("text/html") && html == null -> html = text(p)
                p.isMimeType("text/plain") && plain == null && p.fileName == null -> plain = text(p)
                (p.isMimeType("text/html") || p.isMimeType("text/plain")) && p.fileName == null -> {
                    // A second text part in a mixed message: append it instead of dropping it.
                    if (p.isMimeType("text/html")) html = (html ?: "") + text(p)
                    else plain = (plain?.let { it + "\n\n" } ?: "") + text(p)
                }
                else -> saveAttachment(p)
            }
        }

        walk(msg)
        return Content(html, plain, atts)
    }

    fun text(p: Part): String {
        val bytes = p.inputStream.use { it.readBytes() }
        val cs = runCatching { ContentType(p.contentType).getParameter("charset") }.getOrNull()
        return String(bytes, charset(cs))
    }

    fun charset(name: String?): Charset {
        if (name.isNullOrBlank()) return Charsets.UTF_8
        val n = name.trim().trim('"').lowercase()
        return runCatching {
            when (n) {
                "us-ascii", "ascii" -> Charsets.UTF_8
                "ks_c_5601-1987" -> Charset.forName("EUC-KR")
                "iso-2022-jp", "iso2022jp" -> Charset.forName("ISO-2022-JP")
                else -> Charset.forName(MimeUtility.javaCharset(n))
            }
        }.getOrDefault(Charsets.UTF_8)
    }
}
