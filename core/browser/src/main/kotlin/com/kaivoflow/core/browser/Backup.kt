package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/**
 * A full copy of the browser's own data for moving to a new phone: settings, bookmarks, history, start-page
 * shortcuts, user scripts and site rules. Passwords are deliberately left out (they have their own encrypted
 * export) and so are cookies.
 */
@Serializable
data class BrowserBackup(
    val version: Int = 1,
    val createdAt: Long = 0,
    val settings: BrowserSettings = BrowserSettings(),
    val library: BrowserLibrary = BrowserLibrary(),
)

/** Bookmarks as the HTML file every desktop and mobile browser can import and export. */
object BookmarkHtml {

    fun format(bookmarks: List<Bookmark>): String = buildString {
        append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
        append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
        bookmarks.groupBy { it.folder }.toSortedMap().forEach { (folder, items) ->
            val indent = if (folder.isBlank()) "    " else "        "
            if (folder.isNotBlank()) append("    <DT><H3>").append(escape(folder)).append("</H3>\n    <DL><p>\n")
            items.forEach { b ->
                append(indent).append("<DT><A HREF=\"").append(escape(b.url)).append("\" ADD_DATE=\"").append(b.addedAt / 1000).append("\">")
                    .append(escape(b.title)).append("</A>\n")
            }
            if (folder.isNotBlank()) append("    </DL><p>\n")
        }
        append("</DL><p>\n")
    }

    /** Every link in the file with its title and the folder it sits in (nested folders joined with " / "). */
    fun parse(html: String, now: Long = 0): List<Bookmark> {
        val out = mutableListOf<Bookmark>()
        val folders = ArrayDeque<String>()
        var pendingFolder: String? = null
        val token = Regex("<H3[^>]*>(.*?)</H3>|<A\\s[^>]*HREF=\"([^\"]+)\"[^>]*>(.*?)</A>|<DL|</DL>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        token.findAll(html).forEach { m ->
            val v = m.value
            when {
                v.startsWith("<H3", true) -> pendingFolder = unescape(m.groupValues[1]).trim()
                v.startsWith("<DL", true) -> { pendingFolder?.let { folders.addLast(it) }; pendingFolder = null }
                v.startsWith("</DL", true) -> if (folders.isNotEmpty()) folders.removeLast()
                else -> {
                    val url = unescape(m.groupValues[2])
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        val added = Regex("ADD_DATE=\"(\\d+)\"", RegexOption.IGNORE_CASE).find(v)?.groupValues?.get(1)?.toLongOrNull()?.times(1000) ?: now
                        val title = unescape(m.groupValues[3].replace(Regex("<[^>]+>"), "")).trim()
                        out += Bookmark(url, title.ifBlank { UrlResolver.hostOf(url) ?: url }, folders.joinToString(" / "), added)
                    }
                }
            }
        }
        return out.distinctBy { it.url }
    }

    /** Adds [incoming] to [library], skipping addresses already bookmarked. Returns the library and how many were new. */
    fun merge(library: BrowserLibrary, incoming: List<Bookmark>): Pair<BrowserLibrary, Int> {
        val known = library.bookmarks.map { it.url }.toHashSet()
        val fresh = incoming.filter { known.add(it.url) }
        return library.copy(bookmarks = library.bookmarks + fresh) to fresh.size
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}
