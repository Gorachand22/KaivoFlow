package com.kaivoflow.core.browser

import java.net.URLEncoder

/**
 * Turns what a person typed in the address bar into something a WebView can load.
 *
 * "example.com" becomes https, "localhost:8080" stays http, "what is kotlin" becomes a search, and schemes the
 * browser understands (http, https, file, about, data, javascript, kaivo) pass through untouched.
 */
object UrlResolver {

    private val passThroughSchemes = setOf("http", "https", "file", "about", "data", "javascript", "kaivo", "blob", "content",
        "mailto", "tel", "sms", "intent", "market", "geo")
    private val schemeRegex = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")
    private val ipv4 = Regex("^(\\d{1,3}\\.){3}\\d{1,3}(:\\d+)?(/.*)?$")
    private val hostLike = Regex("^[\\w-]+(\\.[\\w-]+)+(:\\d+)?([/?#].*)?$")
    private val localhost = Regex("^localhost(:\\d+)?([/?#].*)?$", RegexOption.IGNORE_CASE)

    fun resolve(input: String, engine: SearchEngine, customSearchUrl: String = ""): String {
        val text = input.trim()
        if (text.isEmpty()) return BrowserSettings.HOMEPAGE_START

        schemeRegex.find(text)?.let { match ->
            val scheme = match.groupValues[1].lowercase()
            // "localhost:3000" and "example.com:8080" look like schemes but are host:port.
            val rest = text.substring(match.range.last + 1)
            val isHostPort = rest.takeWhile { it != '/' }.all { it.isDigit() } && rest.isNotEmpty() && !rest.startsWith("//")
            if (!isHostPort) {
                return if (scheme in passThroughSchemes || rest.startsWith("//")) text else search(text, engine, customSearchUrl)
            }
        }
        if (text.contains(' ')) return search(text, engine, customSearchUrl)
        if (localhost.matches(text) || ipv4.matches(text)) return "http://$text"
        if (hostLike.matches(text) && hasPlausibleTld(text)) return "https://$text"
        return search(text, engine, customSearchUrl)
    }

    fun search(query: String, engine: SearchEngine, customSearchUrl: String = ""): String {
        val template = if (engine == SearchEngine.Custom && customSearchUrl.contains("%s")) customSearchUrl.trim() else engine.queryUrl
        return template.replace("%s", URLEncoder.encode(query, "UTF-8"))
    }

    /** True when [url] is one of the browser's own pages rather than the web. */
    fun isInternal(url: String?): Boolean = url == null || url.startsWith("kaivo:") || url == "about:blank"

    /** The host of [url], lower case, without "www.", or null when there is none. */
    fun hostOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        if (!url.contains("://")) return null
        val afterScheme = url.substringAfter("://")
        val host = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@').substringBefore(':').lowercase()
        if (host.isEmpty()) return null
        return host.removePrefix("www.")
    }

    /** What the address bar shows when it is not focused: the host for web pages, nothing for the start page. */
    fun displayText(url: String?): String = when {
        isInternal(url) -> ""
        else -> url.orEmpty()
    }

    private fun hasPlausibleTld(text: String): Boolean {
        val host = text.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        val tld = host.substringAfterLast('.', "")
        return tld.length >= 2 && tld.all { it.isLetter() } || tld.startsWith("xn--")
    }
}
