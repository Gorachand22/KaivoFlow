package com.kaivoflow.feature.browser.engine

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque

/** One console line from a page. */
data class ConsoleEntry(val time: Long, val level: String, val message: String, val source: String)

/** One request a page made, as the browser saw it. [status] is known only for failed responses. */
data class NetworkEntry(
    val time: Long,
    val url: String,
    val method: String,
    val type: String,
    val mainFrame: Boolean,
    val blocked: Boolean,
    val status: Int? = null,
)

/**
 * What the developer tools show: console output and every request, per tab, in small ring buffers.
 * Written from WebView threads, read by the UI; nothing leaves the phone.
 */
object DevLog {
    private const val MAX_CONSOLE = 400
    private const val MAX_NETWORK = 800
    private val console = ConcurrentHashMap<String, ConcurrentLinkedDeque<ConsoleEntry>>()
    private val network = ConcurrentHashMap<String, ConcurrentLinkedDeque<NetworkEntry>>()

    fun console(tabId: String): List<ConsoleEntry> = console[tabId]?.toList().orEmpty()
    fun network(tabId: String): List<NetworkEntry> = network[tabId]?.toList().orEmpty()

    fun addConsole(tabId: String, level: String, message: String, source: String) {
        val q = console.getOrPut(tabId) { ConcurrentLinkedDeque() }
        q.addLast(ConsoleEntry(System.currentTimeMillis(), level, message.take(4_000), source))
        while (q.size > MAX_CONSOLE) q.pollFirst()
    }

    fun addRequest(tabId: String, url: String, method: String, accept: String?, mainFrame: Boolean, blocked: Boolean) {
        val q = network.getOrPut(tabId) { ConcurrentLinkedDeque() }
        if (mainFrame) q.clear()
        q.addLast(NetworkEntry(System.currentTimeMillis(), url, method, typeOf(url, accept, mainFrame), mainFrame, blocked))
        while (q.size > MAX_NETWORK) q.pollFirst()
    }

    fun markStatus(tabId: String, url: String, status: Int) {
        val q = network[tabId] ?: return
        val hit = q.lastOrNull { it.url == url } ?: return
        q.remove(hit)
        q.addLast(hit.copy(status = status))
    }

    fun clear(tabId: String) { console.remove(tabId); network.remove(tabId) }
    fun clearConsole(tabId: String) { console.remove(tabId) }

    /** A rough kind for filtering the network list. */
    fun typeOf(url: String, accept: String?, mainFrame: Boolean): String {
        if (mainFrame) return "doc"
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val ext = path.substringAfterLast('.', "")
        return when {
            ext in setOf("js", "mjs") -> "js"
            ext == "css" -> "css"
            ext in setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp") -> "img"
            ext in setOf("woff", "woff2", "ttf", "otf", "eot") -> "font"
            ext in setOf("mp4", "webm", "m3u8", "ts", "mp3", "m4a", "aac", "ogg", "mpd", "m4s") -> "media"
            ext == "json" || accept?.contains("json") == true -> "xhr"
            accept?.startsWith("image/") == true -> "img"
            accept?.contains("text/css") == true -> "css"
            accept?.contains("text/html") == true -> "doc"
            else -> "xhr"
        }
    }
}
