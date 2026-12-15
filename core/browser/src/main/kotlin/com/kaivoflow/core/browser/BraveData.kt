package com.kaivoflow.core.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLDecoder
import java.util.Base64

/**
 * A Chrome/WebExtension match pattern (scheme, a host such as "star-dot-example.com", and a path, each with wildcards), as Brave's debounce and clean-URL rules use.
 * The path part is matched against path + query.
 */
class MatchPattern private constructor(private val scheme: String, private val host: String, private val subdomains: Boolean, private val path: Regex) {
    fun matches(url: String): Boolean {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return false
        val sch = url.substring(0, schemeEnd).lowercase()
        if (scheme == "*") { if (sch != "http" && sch != "https") return false } else if (sch != scheme) return false
        val rest = url.substring(schemeEnd + 3)
        val hostEnd = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val h = rest.substring(0, hostEnd).substringAfterLast('@').substringBefore(':').lowercase()
        val hostOk = when {
            host == "*" -> true
            subdomains -> h == host || h.endsWith(".$host")
            else -> h == host
        }
        if (!hostOk) return false
        val p = rest.substring(hostEnd).substringBefore('#').ifEmpty { "/" }
        return path.matches(p)
    }

    companion object {
        fun parse(pattern: String): MatchPattern? {
            val se = pattern.indexOf("://").takeIf { it > 0 } ?: return null
            val scheme = pattern.substring(0, se).lowercase()
            val rest = pattern.substring(se + 3)
            val slash = rest.indexOf('/').takeIf { it >= 0 } ?: return null
            var host = rest.substring(0, slash).lowercase()
            val sub = host.startsWith("*.")
            if (sub) host = host.removePrefix("*.")
            val path = rest.substring(slash).split('*').joinToString(".*") { Regex.escape(it) }
            return MatchPattern(scheme, host, sub, Regex(path, RegexOption.DOT_MATCHES_ALL))
        }
    }
}

private fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

/**
 * Brave's debouncing: links that bounce through a tracker (`tracker.com/r?url=https://real.site/…`) go straight
 * to where they lead, so the tracker never sees the visit. Same rule format and actions as Brave's debounce.json.
 */
class Debouncer(private val rules: List<Rule>) {
    class Rule(val include: List<MatchPattern>, val exclude: List<MatchPattern>, val action: String, val param: String, val prependScheme: String?, val template: String?, val deAmp: Boolean) {
        val regex: Regex? by lazy { if (action.startsWith("regex-path")) runCatching { Regex(param) }.getOrNull() else null }
    }

    val size: Int get() = rules.size

    /** Where [url] really leads, or null when it is not a bounce link (or leads back to the same site). */
    fun target(url: String, deAmp: Boolean = true): String? {
        var current = url
        var hops = 0
        // A bounce can wrap another bounce; follow a few, as Brave does.
        while (hops < 4) {
            val next = step(current, deAmp) ?: break
            current = next
            hops++
        }
        return current.takeIf { hops > 0 && it != url }
    }

    private fun step(url: String, deAmp: Boolean): String? {
        for (r in rules) {
            if (r.deAmp && !deAmp) continue
            if (r.include.none { it.matches(url) } || r.exclude.any { it.matches(url) }) continue
            val dest = when {
                r.action == "redirect" || r.action == "base64,redirect" -> {
                    val raw = query(url, r.param) ?: continue
                    if (r.action.startsWith("base64")) runCatching { String(Base64.getUrlDecoder().decode(raw.trim().replace('+', '-').replace('/', '_').trimEnd('='))) }.getOrNull() ?: continue else raw
                }
                r.action == "regex-path" -> {
                    val m = r.regex?.find(path(url)) ?: continue
                    val joined = m.groupValues.drop(1).joinToString("")
                    if (r.prependScheme != null) "${r.prependScheme}://$joined" else joined
                }
                r.action == "regex-path-template" -> {
                    val m = r.regex?.find(path(url)) ?: continue
                    var t = r.template ?: continue
                    m.groupValues.drop(1).forEachIndexed { i, g -> t = t.replace("$${i + 1}", g) }
                    t
                }
                else -> continue
            }
            val lower = dest.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) continue
            val from = UrlResolver.hostOf(url) ?: continue
            val to = UrlResolver.hostOf(dest) ?: continue
            // Brave only debounces to another site; a same-site "bounce" is usually the site's own logic.
            if (r.action == "redirect" && AdBlocker.baseDomain(from) == AdBlocker.baseDomain(to)) continue
            return dest
        }
        return null
    }

    private fun path(url: String): String {
        val rest = url.substringAfter("://")
        val i = rest.indexOf('/')
        return if (i < 0) "/" else rest.substring(i).substringBefore('#')
    }

    private fun query(url: String, name: String): String? {
        val q = url.substringBefore('#').substringAfter('?', "")
        if (q.isEmpty()) return null
        for (part in q.split('&')) {
            val k = part.substringBefore('=')
            if (k == name) return runCatching { URLDecoder.decode(part.substringAfter('=', ""), "UTF-8") }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
        return null
    }

    companion object {
        val EMPTY = Debouncer(emptyList())

        fun parse(json: String): Debouncer = runCatching {
            val rules = Json.parseToJsonElement(json).jsonArray.mapNotNull { el ->
                val o = el.jsonObject
                val action = o.string("action") ?: return@mapNotNull null
                val param = o.string("param") ?: return@mapNotNull null
                Debouncer.Rule(
                    o.strings("include").mapNotNull(MatchPattern::parse), o.strings("exclude").mapNotNull(MatchPattern::parse),
                    action, param, o.string("prepend_scheme"), o.string("redirect_url_template"), o.string("pref")?.contains("de_amp") == true,
                ).takeIf { it.include.isNotEmpty() }
            }
            Debouncer(rules)
        }.getOrDefault(EMPTY)
    }
}

/** Brave's clean-urls.json: the tracking parameters each site adds to its own links (Facebook's __cft__, etc.). */
class CleanUrls(private val rules: List<Rule>) {
    class Rule(val include: List<MatchPattern>, val exclude: List<MatchPattern>, val params: Set<String>)

    val size: Int get() = rules.size

    /** Parameters to strip from [url]. */
    fun params(url: String): Set<String> {
        if (rules.isEmpty() || '?' !in url) return emptySet()
        val out = HashSet<String>()
        for (r in rules) if (r.include.any { it.matches(url) } && r.exclude.none { it.matches(url) }) out += r.params
        return out
    }

    companion object {
        val EMPTY = CleanUrls(emptyList())

        fun parse(json: String): CleanUrls = runCatching {
            CleanUrls(Json.parseToJsonElement(json).jsonArray.map { el ->
                val o = el.jsonObject
                Rule(o.strings("include").mapNotNull(MatchPattern::parse), o.strings("exclude").mapNotNull(MatchPattern::parse), o.strings("params").toSet())
            })
        }.getOrDefault(EMPTY)
    }
}

/**
 * Brave's "HTTPS by default": plain-http addresses open over https first. Sites on Brave's exception list, local
 * addresses and sites that already failed over https this session stay on http.
 */
class HttpsUpgrade(private val exceptions: Set<String>) {
    val size: Int get() = exceptions.size

    /** The https address to try instead of [url], or null to load it as it is. */
    fun upgrade(url: String, failed: Set<String>): String? {
        if (!url.startsWith("http://", ignoreCase = true)) return null
        val host = UrlResolver.hostOf(url)?.lowercase() ?: return null
        if (host in failed || isLocal(host)) return null
        if (host in exceptions || AdBlocker.baseDomain(host) in exceptions) return null
        // Explicit ports usually mean a dev server or device UI that has no https.
        val authority = url.substring(7).substringBefore('/').substringBefore('?')
        if (authority.substringAfterLast('@').contains(':')) return null
        return "https://" + url.substring(7)
    }

    companion object {
        val EMPTY = HttpsUpgrade(emptySet())
        fun parse(text: String) = HttpsUpgrade(text.lineSequence().map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }.toSet())

        fun isLocal(host: String): Boolean =
            host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home") ||
                host.endsWith(".internal") || host.endsWith(".onion") || host.endsWith(".test") || '.' !in host ||
                host.startsWith("[") || host.all { it.isDigit() || it == '.' }
    }
}
