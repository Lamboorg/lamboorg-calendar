package com.lamboorg.mail.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import java.net.URLEncoder

/**
 * Makes e-mail HTML safe to show: no scripts, frames, forms or event handlers; remote content is
 * only flagged here (the viewer blocks or proxies it); inline images point at a local address;
 * the quoted earlier conversation is folded away behind a "•••" toggle.
 */
object HtmlCleaner {
    const val LOCAL_HOST = "lamboorg.local"
    const val CID_PREFIX = "https://$LOCAL_HOST/cid/"

    class Rendered(val html: String, val text: String, val hasRemote: Boolean, val hasCid: Boolean)

    private val urlRegex = Regex("""(https?://[^\s<>"')\]]+[^\s<>"').,;:!?\]])""")
    private val cssUrl = Regex("""url\(\s*['"]?\s*(https?:)?//""", RegexOption.IGNORE_CASE)

    fun render(html: String?, plain: String?): Rendered {
        val doc: Document = if (!html.isNullOrBlank()) Jsoup.parse(html) else Jsoup.parse(plainToHtml(plain.orEmpty()))
        doc.outputSettings().prettyPrint(false)

        doc.select("script, noscript, iframe, frame, frameset, object, embed, applet, base, meta[http-equiv], portal").remove()
        doc.select("form").unwrap()
        doc.select("input, button, select, textarea").remove()

        var remote = false
        var cid = false
        doc.select("link").forEach { l ->
            if (l.attr("href").isNotBlank()) remote = true
            l.remove()
        }
        for (el in doc.getAllElements()) {
            for (attr in el.attributes().asList().toList()) {
                val name = attr.key.lowercase()
                val value = attr.value.trim()
                when {
                    name.startsWith("on") -> el.removeAttr(attr.key)
                    value.lowercase().replace(Regex("\\s"), "").startsWith("javascript:") -> el.removeAttr(attr.key)
                    name == "style" && cssUrl.containsMatchIn(value) -> remote = true
                    name == "background" && (value.startsWith("http", true) || value.startsWith("//")) -> remote = true
                    name == "srcset" -> el.removeAttr(attr.key)
                }
            }
            if (el.tagName() == "style" && cssUrl.containsMatchIn(el.data())) remote = true
        }
        for (img in doc.select("img[src], video[poster], image")) {
            val src = img.attr("src").trim()
            when {
                src.startsWith("cid:", true) -> {
                    img.attr("src", CID_PREFIX + URLEncoder.encode(src.substring(4), "UTF-8"))
                    cid = true
                }
                src.startsWith("http", true) || src.startsWith("//") -> remote = true
            }
        }
        for (a in doc.select("a[href]")) {
            a.attr("rel", "noreferrer noopener")
            a.removeAttr("target")
        }

        val text = snippetText(doc)
        foldQuote(doc)
        return Rendered(doc.body().html(), text, remote, cid)
    }

    private fun snippetText(doc: Document): String {
        val copy = doc.body().clone()
        copy.select(QUOTE_SELECTOR).remove()
        copy.select("style, title, head").remove()
        return copy.text().replace(Regex("\\s+"), " ").trim().take(300)
    }

    private const val QUOTE_SELECTOR =
        "blockquote.protonmail_quote, div.protonmail_quote, .gmail_quote, blockquote[type=cite], div.moz-cite-prefix ~ blockquote, #appendonsend ~ *, div#divRplyFwdMsg"

    /** Wraps the quoted earlier messages in a toggle that works without JavaScript. */
    private fun foldQuote(doc: Document) {
        val quote: Element = doc.select(QUOTE_SELECTOR).firstOrNull() ?: return
        // Only fold it when it's the tail of the message (replies quote below).
        val wrapper = doc.createElement("div").addClass("lm-quote")
        quote.before(wrapper)
        val toggleId = "lmq"
        wrapper.appendElement("input").attr("type", "checkbox").attr("id", toggleId).addClass("lm-quote-toggle")
        wrapper.appendElement("label").attr("for", toggleId).addClass("lm-quote-dots").text("•••")
        val body = wrapper.appendElement("div").addClass("lm-quote-body")
        var node = quote.nextSibling()
        quote.remove()
        body.appendChild(quote)
        while (node != null) {
            val next = node.nextSibling()
            node.remove()
            body.appendChild(node)
            node = next
        }
    }

    /** Undoes [foldQuote] (for quoting a message in a reply). */
    fun unfold(html: String): String {
        val doc = Jsoup.parseBodyFragment(html)
        doc.outputSettings().prettyPrint(false)
        doc.select("input.lm-quote-toggle, label.lm-quote-dots").remove()
        doc.select("div.lm-quote-body, div.lm-quote").unwrap()
        return doc.body().html()
    }

    fun plainToHtml(text: String): String {
        val escaped = Entities.escape(text)
        val linked = urlRegex.replace(escaped) { m -> """<a href="${m.value}">${m.value}</a>""" }
        // Lines starting with ">" are quotes.
        val lines = linked.split('\n')
        val sb = StringBuilder("""<div class="lm-plain">""")
        var inQuote = false
        for (line in lines) {
            val q = line.startsWith("&gt;")
            if (q && !inQuote) { sb.append("""<blockquote type="cite">"""); inQuote = true }
            if (!q && inQuote) { sb.append("</blockquote>"); inQuote = false }
            sb.append(if (q) line.removePrefix("&gt;").removePrefix(" ") else line).append("<br>")
        }
        if (inQuote) sb.append("</blockquote>")
        sb.append("</div>")
        return sb.toString()
    }

    /** Plain text of an HTML fragment (for replies, snippets, the assistant). */
    fun toText(html: String): String {
        val doc = Jsoup.parse(html)
        doc.select("br").append("\\n")
        doc.select("p, div, li, tr, h1, h2, h3, h4").prepend("\\n")
        return doc.text().replace("\\n", "\n").lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }
}
