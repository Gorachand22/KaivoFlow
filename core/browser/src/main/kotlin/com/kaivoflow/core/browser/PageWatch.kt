package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/**
 * A page the person asked to be told about when it changes (a price, a results page, a stock notice).
 * Only the readable text is compared, so ads, timestamps in scripts and markup changes don't count.
 */
@Serializable
data class PageWatch(
    val id: String,
    val url: String,
    val title: String,
    /** Only watch the part of the page around this text (empty: the whole page). */
    val focus: String = "",
    /** Minutes between checks (WorkManager's floor is 15). */
    val everyMinutes: Int = 60,
    val lastText: String = "",
    val lastChecked: Long = 0,
    val changedAt: Long = 0,
    /** What changed last time, shown in the list and the notification. */
    val lastChange: String = "",
    val unseen: Boolean = false,
    val error: String = "",
)

object PageDiff {
    private val drop = Regex("(?is)<(script|style|noscript|template|svg|head)\\b.*?</\\1>")
    private val comment = Regex("(?s)<!--.*?-->")
    private val block = Regex("(?i)</?(p|div|li|tr|h[1-6]|br|section|article|header|footer|td|th|ul|ol|table|main|nav)\\b[^>]*>")
    private val tag = Regex("(?s)<[^>]+>")
    private val entities = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'", "&nbsp;" to " ", "&#160;" to " ")

    /** The page's readable text, one block per line. */
    fun visibleText(html: String): String {
        var t = html.replace(comment, " ").replace(drop, " ").replace(block, "\n").replace(tag, " ")
        entities.forEach { (k, v) -> t = t.replace(k, v) }
        t = t.replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.takeIf { it in 32..0x10FFFF }?.let { String(Character.toChars(it)) } ?: " " }
        return t.lineSequence().map { it.replace(Regex("[ \\t\\u00a0]+"), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** The lines around [focus] (or everything when [focus] is blank or missing). */
    fun focused(text: String, focus: String, context: Int = 3): String {
        if (focus.isBlank()) return text
        val lines = text.lines()
        val at = lines.indexOfFirst { it.contains(focus, ignoreCase = true) }
        if (at < 0) return ""
        return lines.subList((at - context).coerceAtLeast(0), (at + context + 1).coerceAtMost(lines.size)).joinToString("\n")
    }

    /** A short human summary of what's new in [new] compared with [old] (empty: nothing changed). */
    fun summary(old: String, new: String, max: Int = 160): String {
        if (old == new) return ""
        val before = old.lines().toHashSet()
        val added = new.lines().filter { it !in before && it.length > 1 }
        val removed = old.lines().toHashSet().apply { removeAll(new.lines().toSet()) }.size
        val text = when {
            added.isNotEmpty() -> added.joinToString(" · ")
            removed > 0 -> "$removed line${if (removed == 1) "" else "s"} removed"
            else -> "The order changed"
        }
        return if (text.length > max) text.take(max - 1) + "…" else text
    }
}

/** Reads the text of a page saved as MHTML (Menu › Save page), for searching inside saved pages. */
object Mhtml {
    fun text(raw: String): String {
        val boundary = Regex("boundary=\"?([^\"\\s;]+)\"?", RegexOption.IGNORE_CASE).find(raw.take(4000))?.groupValues?.get(1)
        val parts = if (boundary != null) raw.split("--$boundary") else listOf(raw)
        val out = StringBuilder()
        for (part in parts) {
            val split = Regex("\\r?\\n\\r?\\n").find(part) ?: continue
            val headers = part.substring(0, split.range.first).lowercase()
            if (!headers.contains("content-type: text/html")) continue
            val body = part.substring(split.range.last + 1)
            val html = when {
                headers.contains("quoted-printable") -> quotedPrintable(body)
                headers.contains("base64") -> runCatching { String(java.util.Base64.getMimeDecoder().decode(body.trim())) }.getOrDefault("")
                else -> body
            }
            out.append(PageDiff.visibleText(html)).append('\n')
        }
        return out.toString().trim()
    }

    fun quotedPrintable(s: String): String {
        val joined = s.replace("=\r\n", "").replace("=\n", "")
        val bytes = java.io.ByteArrayOutputStream(joined.length)
        var i = 0
        while (i < joined.length) {
            val c = joined[i]
            if (c == '=' && i + 2 <= joined.lastIndex) {
                val hex = joined.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) { bytes.write(hex); i += 3; continue }
            }
            val b = c.toString().toByteArray(Charsets.UTF_8)
            bytes.write(b, 0, b.size)
            i++
        }
        return bytes.toString("UTF-8")
    }

    /** The words around the first [query] hit in [text] (null: no hit). */
    fun snippet(text: String, query: String, radius: Int = 50): String? {
        val at = text.indexOf(query, ignoreCase = true)
        if (at < 0) return null
        val start = (at - radius).coerceAtLeast(0)
        val end = (at + query.length + radius).coerceAtMost(text.length)
        return (if (start > 0) "…" else "") + text.substring(start, end).replace('\n', ' ') + (if (end < text.length) "…" else "")
    }
}
