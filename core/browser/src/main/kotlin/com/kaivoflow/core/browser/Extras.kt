package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/** Every action the long-press menu can offer. The person picks which show and in what order. */
@Serializable
enum class LongPressItem(val label: String, val target: Target) {
    OpenInDownloadEditor("Open link in download editor", Target.Link),
    Preview("Preview", Target.Link),
    PreviewNoImages("Preview (block images)", Target.Link),
    HideElement("Hide element", Target.Any),
    HideElementPanel("Hide element (choose)", Target.Any),
    OpenInApp("Open in app", Target.Link),
    OpenInNewTab("Open in new tab", Target.Link),
    OpenInBackgroundTab("Open in background tab", Target.Link),
    OpenInPrivateTab("Open in private tab", Target.Link),
    OpenInGroup("Open in tab group", Target.Link),
    CopyLinkText("Copy link text", Target.Link),
    CopyLink("Copy link", Target.Link),
    ShareLink("Share link", Target.Link),
    DownloadVideo("Download video", Target.Video),
    PlayVideoFullscreen("Play video", Target.Video),
    CopyVideoLink("Copy video link", Target.Video),
    PreviewImage("Preview image", Target.Image),
    ViewImage("Open image in new tab", Target.Image),
    DownloadImage("Download image", Target.Image),
    SearchByImage("Search by image", Target.Image),
    CopyImageLink("Copy image link", Target.Image),
    ShareImageLink("Share image link", Target.Image),
    ShareImage("Share image", Target.Image),
    OpenInGoogleLens("Open image in Google Lens", Target.Image),
    UnmaskMedia("Show this media (unmask)", Target.Media);

    enum class Target { Link, Image, Video, Media, Any }

    companion object {
        val DEFAULT_ORDER: List<LongPressItem> = entries.toList()

        /** Saved order, with items added in newer versions appended at the end. */
        fun resolve(order: List<String>, hidden: Set<String>): List<Pair<LongPressItem, Boolean>> {
            val known = order.mapNotNull { name -> entries.firstOrNull { it.name == name } }
            val all = known + entries.filterNot { it in known }
            return all.map { it to (it.name !in hidden) }
        }
    }
}

/** A user script: JavaScript the person adds, run on pages whose address matches. */
@Serializable
data class UserScript(
    val id: String,
    val name: String,
    val code: String,
    val matches: List<String> = listOf("*"),
    val excludes: List<String> = emptyList(),
    val runAtStart: Boolean = false,
    val enabled: Boolean = true,
) {
    fun appliesTo(url: String): Boolean = enabled &&
        matches.any { UrlPattern.matches(it, url) } && excludes.none { UrlPattern.matches(it, url) }

    companion object {
        /**
         * Builds a script from pasted code, reading a Greasemonkey/Tampermonkey header when there is one
         * (`@name`, `@match`, `@include`, `@exclude`, `@run-at`).
         */
        fun fromSource(id: String, code: String, fallbackName: String = "My script"): UserScript {
            val header = Regex("//\\s*==UserScript==(.*?)//\\s*==/UserScript==", RegexOption.DOT_MATCHES_ALL).find(code)?.groupValues?.get(1).orEmpty()
            fun values(key: String) = Regex("//\\s*@$key\\s+(.+)").findAll(header).map { it.groupValues[1].trim() }.toList()
            val matches = (values("match") + values("include")).ifEmpty { listOf("*") }
            return UserScript(
                id = id,
                name = values("name").firstOrNull() ?: fallbackName,
                code = code,
                matches = matches,
                excludes = values("exclude"),
                runAtStart = values("run-at").firstOrNull() == "document-start",
            )
        }
    }
}

/** Match patterns such as "any scheme, any subdomain of example.com, any path", a URL prefix with a star, or a bare star. */
object UrlPattern {
    fun matches(pattern: String, url: String): Boolean {
        val p = pattern.trim()
        if (p == "*" || p == "<all_urls>" || p.isEmpty()) return url.startsWith("http")
        return toRegex(p).containsMatchIn(url)
    }

    /** Same rules as [toRegex], as a JavaScript regex source (no Java-only `\Q…\E` quoting). */
    fun toJsRegex(pattern: String): String {
        val p = pattern.trim()
        if (p == "*" || p == "<all_urls>" || p.isEmpty()) return "^https?://"
        if (p.startsWith("/") && p.endsWith("/") && p.length > 2) return p.substring(1, p.length - 1)
        fun esc(s: String) = s.replace(Regex("[.*+?^\${}()|\\[\\]\\\\/]")) { "\\" + it.value }
        val sb = StringBuilder("^")
        var rest = p
        val schemeHost = Regex("^(\\*|https?)://(\\*\\.)?([^/]*)(/.*)?$").find(p)
        if (schemeHost != null) {
            val (scheme, sub, host, path) = schemeHost.destructured
            sb.append(if (scheme == "*") "https?" else esc(scheme)).append("://")
            if (sub.isNotEmpty()) sb.append("([^/]*\\.)?")
            sb.append(host.split('*').joinToString("[^/]*") { esc(it) })
            rest = path.ifEmpty { "/*" }
        }
        sb.append(rest.split('*').joinToString(".*") { esc(it) }).append('$')
        return sb.toString()
    }

    fun toRegex(pattern: String): Regex {
        val p = pattern.trim()
        if (p.startsWith("/") && p.endsWith("/") && p.length > 2) return Regex(p.substring(1, p.length - 1))
        val sb = StringBuilder("^")
        var rest = p
        // A "star dot" host wildcard also matches the bare domain.
        val schemeHost = Regex("^(\\*|https?)://(\\*\\.)?([^/]*)(/.*)?$").find(p)
        if (schemeHost != null) {
            val (scheme, sub, host, path) = schemeHost.destructured
            sb.append(if (scheme == "*") "https?" else Regex.escape(scheme)).append("://")
            if (sub.isNotEmpty()) sb.append("([^/]*\\.)?")
            sb.append(host.split('*').joinToString("[^/]*") { Regex.escape(it) })
            rest = path.ifEmpty { "/*" }
        }
        sb.append(rest.split('*').joinToString(".*") { Regex.escape(it) })
        sb.append('$')
        return Regex(sb.toString())
    }
}

/** Builds the CSS and script that blur images and videos until tapped ("media mask"). */
object MediaMask {
    const val OFF_CLASS = "kaivo-mask-off"
    const val REVEALED_ATTR = "data-kaivo-shown"

    fun css(blurPx: Int): String {
        val sel = listOf("img", "video", "picture", "canvas", "svg image", "[data-kaivo-bg]", "iframe[src*=\"youtube\"]", "iframe[src*=\"player\"]")
        val scoped = sel.joinToString(",") { "html:not(.$OFF_CLASS) $it:not([$REVEALED_ATTR])" }
        return "$scoped{filter:blur(${blurPx}px) saturate(.6)!important;transition:filter .25s ease!important}" +
            "html:not(.$OFF_CLASS) [data-kaivo-bg]:not([$REVEALED_ATTR]){background-blend-mode:normal!important}"
    }
}
