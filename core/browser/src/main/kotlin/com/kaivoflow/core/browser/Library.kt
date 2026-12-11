package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

@Serializable
data class HistoryEntry(val url: String, val title: String, val visitedAt: Long)

@Serializable
data class Bookmark(val url: String, val title: String, val folder: String = "", val addedAt: Long = 0L)

/** Saved pages, bookmarks and history for the normal (non-incognito) browser. */
@Serializable
data class BrowserLibrary(
    val history: List<HistoryEntry> = emptyList(),
    val bookmarks: List<Bookmark> = emptyList(),
    val shortcuts: List<Bookmark> = DEFAULT_SHORTCUTS,
) {
    /**
     * Records a visit. A reload of the page just visited updates it in place instead of adding a duplicate, and
     * internal pages are never recorded.
     */
    fun visit(url: String, title: String, now: Long, max: Int = MAX_HISTORY): BrowserLibrary {
        if (UrlResolver.isInternal(url) || !(url.startsWith("http://") || url.startsWith("https://"))) return this
        val head = history.firstOrNull()
        val next = if (head != null && head.url == url) {
            listOf(head.copy(title = title.ifBlank { head.title }, visitedAt = now)) + history.drop(1)
        } else {
            listOf(HistoryEntry(url, title, now)) + history
        }
        return copy(history = next.take(max))
    }

    fun retitle(url: String, title: String): BrowserLibrary {
        if (title.isBlank()) return this
        val head = history.firstOrNull() ?: return this
        return if (head.url == url) copy(history = listOf(head.copy(title = title)) + history.drop(1)) else this
    }

    fun clearHistory(): BrowserLibrary = copy(history = emptyList())
    fun removeHistory(url: String): BrowserLibrary = copy(history = history.filterNot { it.url == url })

    fun isBookmarked(url: String?): Boolean = url != null && bookmarks.any { it.url == url }

    fun toggleBookmark(url: String, title: String, now: Long): BrowserLibrary =
        if (isBookmarked(url)) copy(bookmarks = bookmarks.filterNot { it.url == url })
        else copy(bookmarks = listOf(Bookmark(url, title.ifBlank { UrlResolver.hostOf(url) ?: url }, addedAt = now)) + bookmarks)

    fun addShortcut(url: String, title: String): BrowserLibrary =
        if (shortcuts.any { it.url == url }) this else copy(shortcuts = (shortcuts + Bookmark(url, title.ifBlank { UrlResolver.hostOf(url) ?: url })).take(MAX_SHORTCUTS))

    fun removeShortcut(url: String): BrowserLibrary = copy(shortcuts = shortcuts.filterNot { it.url == url })

    /** Address-bar suggestions from bookmarks and history, best match first, unique by URL. */
    fun suggest(query: String, limit: Int = 6): List<HistoryEntry> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val fromBookmarks = bookmarks.filter { it.url.contains(q, true) || it.title.contains(q, true) }.map { HistoryEntry(it.url, it.title, it.addedAt) }
        val fromHistory = history.filter { it.url.contains(q, true) || it.title.contains(q, true) }
        return (fromBookmarks + fromHistory).distinctBy { it.url }.sortedByDescending { score(it, q) }.take(limit)
    }

    private fun score(e: HistoryEntry, q: String): Int {
        val host = UrlResolver.hostOf(e.url).orEmpty()
        return when {
            host.startsWith(q, true) -> 3
            e.title.startsWith(q, true) -> 2
            else -> 1
        }
    }

    companion object {
        const val MAX_HISTORY = 2_000
        const val MAX_SHORTCUTS = 16
        val DEFAULT_SHORTCUTS = listOf(
            Bookmark("https://www.google.com", "Google"),
            Bookmark("https://www.youtube.com", "YouTube"),
            Bookmark("https://www.wikipedia.org", "Wikipedia"),
            Bookmark("https://github.com", "GitHub"),
            Bookmark("https://www.reddit.com", "Reddit"),
            Bookmark("https://news.google.com", "News"),
            Bookmark("https://x.com", "X"),
            Bookmark("https://www.instagram.com", "Instagram"),
        )
    }
}
