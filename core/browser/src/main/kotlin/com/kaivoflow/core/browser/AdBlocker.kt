package com.kaivoflow.core.browser

/** What a request loads, as filter-list type options (`$script`, `$image`, `$subdocument`…) name it. */
enum class ResourceType {
    Document, Subdocument, Stylesheet, Script, Image, Font, Media, Xhr, Other;

    companion object {
        private val IMAGE = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp")
        private val FONT = setOf("woff", "woff2", "ttf", "otf", "eot")
        private val MEDIA = setOf("mp4", "webm", "m3u8", "ts", "m4s", "mp3", "m4a", "aac", "ogg", "mpd", "mov", "mkv")
        private val UNKNOWN = setOf(Script, Xhr, Other)

        /**
         * The types a request may be, from what a WebView shows of it (its address and Accept header). A request
         * that could be several things (an Accept of anything, with no telling extension) gets all of them, so a rule for
         * any one of those types still applies.
         */
        fun guess(url: String, accept: String?, mainFrame: Boolean = false): Set<ResourceType> {
            if (mainFrame) return setOf(Document)
            val a = accept.orEmpty().lowercase()
            val ext = url.substringBefore('#').substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
            return when {
                a.startsWith("text/css") || ext == "css" -> setOf(Stylesheet)
                a.startsWith("image/") || ext in IMAGE -> setOf(Image)
                a.startsWith("text/html") || a.startsWith("application/xhtml") -> setOf(Subdocument)
                a.startsWith("video/") || a.startsWith("audio/") || ext in MEDIA -> setOf(Media, Xhr)
                ext in FONT -> setOf(Font)
                ext == "js" || ext == "mjs" -> setOf(Script)
                ext == "json" || ext == "xml" -> setOf(Xhr, Other)
                else -> UNKNOWN
            }
        }

        internal fun fromOption(o: String): ResourceType? = when (o) {
            "script" -> Script
            "image" -> Image
            "stylesheet", "css" -> Stylesheet
            "xmlhttprequest", "xhr", "websocket", "ping", "beacon" -> Xhr
            "subdocument", "frame" -> Subdocument
            "media" -> Media
            "font" -> Font
            "object", "other" -> Other
            else -> null
        }
    }
}

/**
 * Network and cosmetic content blocker for real-world filter lists (EasyList, EasyPrivacy, AdGuard, hosts files).
 *
 * Understands:
 *  - hosts files (`0.0.0.0 ads.example.com`) and plain domain lists
 *  - Adblock syntax: `||host^`, `|https://`, `*` and `^` wildcards, `@@` exceptions
 *  - options: `third-party`/`1p`/`3p`, `domain=a.com|~b.com`, `popup`, `document` (whitelist a site),
 *    `elemhide`/`generichide`, `match-case`, `badfilter`; rules needing features a WebView cannot honour
 *    (`redirect=`, `csp=`, `removeparam`, …) are skipped instead of half-applied
 *  - cosmetic rules: `##selector`, `site.com##selector`, `site.com#@#selector`
 *
 * Matching is indexed by the longest literal token of each rule, so a request is checked against a handful
 * of candidates instead of tens of thousands of patterns. Patterns compile to regex lazily, on first use.
 */
class AdBlocker private constructor(
    private val blockedHosts: Set<String>,
    private val allowedHosts: Set<String>,
    private val blockRules: RuleIndex,
    private val exceptionRules: RuleIndex,
    private val popupRules: RuleIndex,
    private val documentAllowHosts: Set<String>,
    private val noCosmeticHosts: Set<String>,
    private val noGenericCosmeticHosts: Set<String>,
    private val genericHide: List<String>,
    private val domainHide: Map<String, List<String>>,
    private val genericHideExceptions: Set<String>,
    private val domainHideExceptions: Map<String, Set<String>>,
) {
    val ruleCount: Int get() = blockedHosts.size + blockRules.size + popupRules.size
    val cosmeticCount: Int get() = genericHide.size + domainHide.values.sumOf { it.size }

    private val cssCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 48
    }

    /**
     * True when a sub-resource request to [url], made by a page on [pageHost], should be dropped.
     * Pages on a host in [whitelist] (the person's own allow list) are never filtered.
     */
    fun shouldBlock(url: String, pageHost: String?, whitelist: Set<String> = emptySet(), types: Set<ResourceType>? = null): Boolean {
        val host = UrlResolver.hostOf(url) ?: return false
        if (pageHost != null && (isListed(pageHost, whitelist) || matchesHost(pageHost, documentAllowHosts))) return false
        if (matchesHost(host, allowedHosts)) return false
        val thirdParty = pageHost != null && baseDomain(pageHost) != baseDomain(host)
        val lower = url.lowercase()
        val tokens = tokenize(lower)
        if (exceptionRules.matches(url, lower, tokens, pageHost, thirdParty, types)) return false
        if (matchesHost(host, blockedHosts)) return true
        return blockRules.matches(url, lower, tokens, pageHost, thirdParty, types)
    }

    /** True when a new window/tab opened by a page on [openerHost] and landing on [url] is an ad pop-up. */
    fun shouldBlockPopup(url: String, openerHost: String?, whitelist: Set<String> = emptySet()): Boolean {
        val host = UrlResolver.hostOf(url) ?: return false
        if (openerHost != null && (isListed(openerHost, whitelist) || matchesHost(openerHost, documentAllowHosts))) return false
        if (matchesHost(host, allowedHosts)) return false
        val lower = url.lowercase()
        val tokens = tokenize(lower)
        val thirdParty = openerHost != null && baseDomain(openerHost) != baseDomain(host)
        if (exceptionRules.matches(url, lower, tokens, openerHost, thirdParty)) return false
        if (matchesHost(host, blockedHosts)) return true
        return popupRules.matches(url, lower, tokens, openerHost, thirdParty)
    }

    /**
     * True when navigating the whole page to [url] should be refused because it is an ad server
     * (used only for navigations the person did not start with a tap, i.e. redirects and scripted jumps).
     */
    fun isAdServer(url: String): Boolean {
        val host = UrlResolver.hostOf(url) ?: return false
        return !matchesHost(host, allowedHosts) && matchesHost(host, blockedHosts)
    }

    /** CSS that hides ad elements on [host]: one `display:none` rule per group of selectors. */
    fun cosmeticCss(host: String?): String {
        if (host == null || matchesHost(host, noCosmeticHosts) || matchesHost(host, documentAllowHosts)) return ""
        synchronized(cssCache) { cssCache[host]?.let { return it } }
        val exceptions = HashSet<String>(genericHideExceptions)
        parents(host).forEach { domainHideExceptions[it]?.let(exceptions::addAll) }
        val selectors = ArrayList<String>()
        parents(host).forEach { d -> domainHide[d]?.let { list -> list.filterTo(selectors) { it !in exceptions } } }
        if (!matchesHost(host, noGenericCosmeticHosts)) genericHide.filterTo(selectors) { it !in exceptions }
        // Groups of selectors: one invalid selector only disables its own group, not the whole sheet.
        val css = selectors.distinct().chunked(40).joinToString("\n") { group -> group.joinToString(",") + "{display:none!important}" }
        synchronized(cssCache) { cssCache[host] = css }
        return css
    }

    companion object {
        val EMPTY: AdBlocker = Builder().build()

        /** True when [host] or a parent domain of it is in [list] (used for the person's allow list). */
        fun isListed(host: String, list: Set<String>): Boolean {
            if (list.isEmpty()) return false
            val h = host.lowercase().removePrefix("www.")
            return list.any { entry -> val e = entry.lowercase().removePrefix("www."); h == e || h.endsWith(".$e") }
        }

        fun parse(text: String): AdBlocker = Builder().add(text).build()

        /** Builds one blocker from several lists at once (much cheaper than merging pairs). */
        fun build(texts: List<String>): AdBlocker = Builder().apply { texts.forEach { add(it) } }.build()

        private val multiPartSuffixes = setOf("co", "com", "net", "org", "gov", "edu", "ac", "or", "ne", "go", "gen", "nic", "res", "firm", "ind")

        /** Registrable domain, close enough for first/third-party decisions (handles co.uk, com.au, co.in…). */
        fun baseDomain(host: String): String {
            val labels = host.lowercase().removePrefix("www.").split('.')
            if (labels.size <= 2) return labels.joinToString(".")
            val sld = labels[labels.size - 2]
            val take = if (labels.last().length == 2 && sld in multiPartSuffixes) 3 else 2
            return labels.takeLast(take).joinToString(".")
        }

        internal fun parents(host: String): Sequence<String> = sequence {
            var h = host.lowercase().removePrefix("www.")
            while (true) {
                yield(h)
                val dot = h.indexOf('.')
                if (dot < 0) break
                h = h.substring(dot + 1)
                if (!h.contains('.')) break
            }
        }

        internal fun matchesHost(host: String, set: Set<String>): Boolean {
            if (set.isEmpty()) return false
            return parents(host).any { it in set }
        }

        internal fun tokenize(lowerUrl: String): Set<String> {
            val out = HashSet<String>()
            var start = -1
            for (i in lowerUrl.indices) {
                val c = lowerUrl[i]
                val word = c in 'a'..'z' || c in '0'..'9'
                if (word && start < 0) start = i
                if (!word && start >= 0) { if (i - start >= 2) out += lowerUrl.substring(start, i); start = -1 }
            }
            if (start >= 0 && lowerUrl.length - start >= 2) out += lowerUrl.substring(start)
            return out
        }

        /** A short built-in list used until the full lists have downloaded. */
        val DEFAULT_RULES = """
            reddit.com##xpromo-new-app-selector
            reddit.com##xpromo-app-selector
            reddit.com##xpromo-bottom-sheet
            reddit.com##shreddit-async-loader[bundlename*="xpromo"]
            reddit.com###xpromo-bottom-sheet
            x.com##[data-testid="BottomBar"] a[href*="app"]
            instagram.com##div[role="dialog"]:has(a[href*="app"])
            ||doubleclick.net^
            ||googlesyndication.com^
            ||googleadservices.com^
            ||google-analytics.com^
            ||googletagservices.com^
            ||googletagmanager.com^
            ||adservice.google.com^
            ||adnxs.com^
            ||adsrvr.org^
            ||advertising.com^
            ||taboola.com^
            ||outbrain.com^
            ||criteo.com^
            ||criteo.net^
            ||pubmatic.com^
            ||rubiconproject.com^
            ||openx.net^
            ||casalemedia.com^
            ||scorecardresearch.com^
            ||quantserve.com^
            ||moatads.com^
            ||amazon-adsystem.com^
            ||adcolony.com^
            ||applovin.com^
            ||propellerads.com^
            ||popads.net^
            ||popcash.net^
            ||exoclick.com^
            ||exosrv.com^
            ||juicyads.com^
            ||trafficjunky.net^
            ||trafficstars.com^
            ||tsyndicate.com^
            ||adsterra.com^
            ||hilltopads.net^
            ||mgid.com^
            ||revcontent.com^
            ||zedo.com^
            ||yieldmo.com^
            ||smartadserver.com^
            ||media.net^
            ||onclickads.net^
            ||adcash.com^
            ||clickadu.com^
            ||a-ads.com^
            ||admaven.com^
            ||ad-maven.com^
            ||realsrv.com^
            ||magsrv.com^
            ||onclkds.com^
            ||whos.amung.us^
            ##.adsbygoogle
            ##[id^="google_ads_iframe"]
            ##[id^="div-gpt-ad"]
            ##.ad-banner
            ##.ad-container
            ##.advertisement
        """.trimIndent()
    }

    /** One network rule, its pattern compiled on first use. */
    internal class NetworkRule(
        private val source: String,
        private val matchCase: Boolean,
        val thirdParty: Boolean?,
        val includeDomains: Set<String>,
        val excludeDomains: Set<String>,
        /** Only these request types (empty: any). */
        val types: Set<ResourceType> = emptySet(),
        /** Never these request types. */
        val notTypes: Set<ResourceType> = emptySet(),
    ) {
        private val regex: Regex? by lazy { runCatching { compile(source, matchCase) }.getOrNull() }

        fun matches(url: String, lower: String, pageHost: String?, isThirdParty: Boolean, possible: Set<ResourceType>? = null): Boolean {
            if (thirdParty != null && thirdParty != isThirdParty) return false
            // A rule for frames only must not block the page's own styles and scripts (and so on for each type).
            if (possible != null) {
                if (types.isNotEmpty() && possible.none { it in types }) return false
                if (notTypes.isNotEmpty() && possible.all { it in notTypes }) return false
            }
            if (includeDomains.isNotEmpty() && (pageHost == null || !matchesHost(pageHost, includeDomains))) return false
            if (excludeDomains.isNotEmpty() && pageHost != null && matchesHost(pageHost, excludeDomains)) return false
            val r = regex ?: return false
            return r.containsMatchIn(if (matchCase) url else lower)
        }

        companion object {
            fun compile(pattern: String, matchCase: Boolean): Regex {
                val p = if (matchCase) pattern else pattern.lowercase()
                val sb = StringBuilder()
                var i = 0
                var body = p
                when {
                    body.startsWith("||") -> { sb.append("^[a-z][a-z0-9+.-]*://([^/?#]*\\.)?"); body = body.substring(2) }
                    body.startsWith("|") -> { sb.append('^'); body = body.substring(1) }
                }
                val endAnchor = body.endsWith("|")
                if (endAnchor) body = body.dropLast(1)
                while (i < body.length) {
                    when (val c = body[i]) {
                        '*' -> sb.append(".*")
                        '^' -> sb.append("(?:[^a-zA-Z0-9_.%-]|$)")
                        else -> if (c.isLetterOrDigit()) sb.append(c) else sb.append('\\').append(c)
                    }
                    i++
                }
                if (endAnchor) sb.append('$')
                return Regex(sb.toString())
            }
        }
    }

    /** Rules bucketed by their best literal token. */
    internal class RuleIndex(private val byToken: Map<String, List<NetworkRule>>, private val untokenized: List<NetworkRule>) {
        val size: Int = byToken.values.sumOf { it.size } + untokenized.size

        fun matches(url: String, lower: String, tokens: Set<String>, pageHost: String?, thirdParty: Boolean, types: Set<ResourceType>? = null): Boolean {
            for (t in tokens) {
                val list = byToken[t] ?: continue
                for (r in list) if (r.matches(url, lower, pageHost, thirdParty, types)) return true
            }
            for (r in untokenized) if (r.matches(url, lower, pageHost, thirdParty, types)) return true
            return false
        }
    }

    private class Builder {
        val blockedHosts = HashSet<String>()
        val allowedHosts = HashSet<String>()
        val block = HashMap<String, MutableList<NetworkRule>>()
        val blockLoose = ArrayList<NetworkRule>()
        val except = HashMap<String, MutableList<NetworkRule>>()
        val exceptLoose = ArrayList<NetworkRule>()
        val popup = HashMap<String, MutableList<NetworkRule>>()
        val popupLoose = ArrayList<NetworkRule>()
        val documentAllow = HashSet<String>()
        val noCosmetic = HashSet<String>()
        val noGeneric = HashSet<String>()
        val genericHide = LinkedHashSet<String>()
        val domainHide = HashMap<String, MutableList<String>>()
        val genericExceptions = HashSet<String>()
        val domainExceptions = HashMap<String, MutableSet<String>>()
        val bad = HashSet<String>()

        private val hostLine = Regex("^(0\\.0\\.0\\.0|127\\.0\\.0\\.1|::1?|::)\\s+([^\\s#]+)")
        private val plainDomain = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")
        private val unsupported = setOf("redirect", "redirect-rule", "csp", "removeparam", "queryprune", "replace", "rewrite", "header",
            "permissions", "urltransform", "empty", "mp4", "uritransform", "urlskip", "cookie", "stealth", "jsonprune", "hls", "removeheader", "network", "app", "extension")

        fun add(text: String): Builder {
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("!") && !it.startsWith("[") && !it.startsWith("#") || it.startsWith("##") || it.startsWith("#@#") }.toList()
            // Lists that are mostly hosts/plain domains treat bare domains as hosts; Adblock lists treat them as patterns.
            val sample = lines.take(300)
            val hostsStyle = sample.isNotEmpty() && sample.count { hostLine.containsMatchIn(it) || plainDomain.matches(it.lowercase()) } > sample.size * 0.6
            lines.forEach { line -> runCatching { addLine(line, hostsStyle) } }
            return this
        }

        private fun addLine(line: String, hostsStyle: Boolean) {
            if (line.startsWith("!") || line.startsWith("[")) return
            hostLine.find(line)?.let { m ->
                val host = m.groupValues[2].lowercase()
                if (host.contains('.') && host != "localhost" && host != "0.0.0.0") blockedHosts += host.removePrefix("www.")
                return
            }
            // Cosmetic
            val ex = line.indexOf("#@#")
            if (ex >= 0) { cosmetic(line.substring(0, ex), line.substring(ex + 3), exception = true); return }
            val hide = line.indexOf("##")
            if (hide >= 0) { cosmetic(line.substring(0, hide), line.substring(hide + 2), exception = false); return }
            if (line.contains("#?#") || line.contains("#$#") || line.contains("#%#") || line.contains("\$\$") || line.startsWith("#")) return

            if (hostsStyle && plainDomain.matches(line.lowercase())) { blockedHosts += line.lowercase().removePrefix("www."); return }
            network(line)
        }

        private fun cosmetic(domainsPart: String, selector: String, exception: Boolean) {
            if (selector.isBlank() || selector.startsWith("+js(") || selector.contains(":-abp-") || selector.contains(":style(") ||
                selector.contains(":remove(") || selector.contains(":matches-") || selector.contains(":upward(") || selector.contains(":xpath(") ||
                selector.contains(":has-text(") || selector.contains(":min-text-length(") || selector.contains(":watch-attr(")) return
            val domains = domainsPart.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val includes = domains.filterNot { it.startsWith("~") }.map { it.removePrefix("www.") }
            val excludes = domains.filter { it.startsWith("~") }.map { it.removePrefix("~").removePrefix("www.") }
            if (exception) {
                if (includes.isEmpty()) genericExceptions += selector
                else includes.forEach { domainExceptions.getOrPut(it) { HashSet() } += selector }
                return
            }
            if (includes.isEmpty()) {
                genericHide += selector
                excludes.forEach { domainExceptions.getOrPut(it) { HashSet() } += selector }
            } else {
                includes.forEach { d -> if (!d.contains('*')) domainHide.getOrPut(d) { ArrayList() } += selector }
            }
        }

        private fun network(raw: String) {
            var line = raw
            val exception = line.startsWith("@@")
            if (exception) line = line.substring(2)
            var thirdParty: Boolean? = null
            val include = HashSet<String>()
            val exclude = HashSet<String>()
            var popupOnly = false
            var document = false
            var elemhide = false
            var generichide = false
            var matchCase = false
            var hasOtherType = false
            val types = HashSet<ResourceType>()
            val notTypes = HashSet<ResourceType>()
            val dollar = line.lastIndexOf('$')
            if (dollar >= 0 && !line.startsWith("/") || dollar >= 0 && dollar > line.lastIndexOf('/')) {
                val options = line.substring(dollar + 1).split(',')
                line = line.substring(0, dollar)
                for (opt in options) {
                    val o = opt.trim().lowercase()
                    val name = o.substringBefore('=')
                    when {
                        name in unsupported || name.startsWith("~") && name.removePrefix("~") in unsupported -> return
                        o == "badfilter" -> { bad += raw.substringBefore("\$badfilter").substringBefore(",badfilter"); return }
                        o == "third-party" || o == "3p" -> thirdParty = true
                        o == "~third-party" || o == "1p" || o == "first-party" || o == "~3p" -> thirdParty = false
                        name == "domain" || name == "from" -> o.substringAfter('=').split('|').forEach { d ->
                            if (d.startsWith("~")) exclude += d.removePrefix("~").removePrefix("www.") else if (d.isNotBlank()) include += d.removePrefix("www.")
                        }
                        o == "popup" -> popupOnly = true
                        o == "document" || o == "doc" -> document = true
                        o == "elemhide" || o == "ehide" -> elemhide = true
                        o == "generichide" || o == "ghide" -> generichide = true
                        o == "match-case" -> matchCase = true
                        o == "important" || o == "all" -> Unit
                        ResourceType.fromOption(o) != null -> { hasOtherType = true; types += ResourceType.fromOption(o)!! }
                        o.startsWith("~") -> ResourceType.fromOption(o.removePrefix("~"))?.let { notTypes += it }
                        else -> Unit
                    }
                }
            }
            if (raw in bad) return
            if (line.startsWith("/") && line.endsWith("/") && line.length > 2) return // regex rules: skipped for speed
            if (line.isEmpty() || line == "*" || line == "|" || line == "||") return

            // Exceptions that switch features off for whole sites.
            if (exception && (document || elemhide || generichide)) {
                val host = simpleHost(line) ?: return
                when {
                    document -> documentAllow += host
                    elemhide -> noCosmetic += host
                    generichide -> noGeneric += host
                }
                if (!hasOtherType) return
            }
            if (document && !exception) return // blocking whole pages is the person's call, not a list's

            val simple = simpleHost(line)
            if (simple != null && thirdParty == null && include.isEmpty() && exclude.isEmpty() && !popupOnly && !matchCase && types.isEmpty() && notTypes.isEmpty()) {
                if (exception) allowedHosts += simple else blockedHosts += simple
                return
            }
            val rule = NetworkRule(line, matchCase, thirdParty, include, exclude, types, notTypes)
            val token = bestToken(line)
            val (map, loose) = when {
                exception -> except to exceptLoose
                popupOnly -> popup to popupLoose
                else -> block to blockLoose
            }
            if (token == null) loose += rule else map.getOrPut(token) { ArrayList(2) } += rule
        }

        /** `||ads.example.com^` (and nothing else) -> `ads.example.com`. */
        private fun simpleHost(pattern: String): String? {
            if (!pattern.startsWith("||")) return null
            val body = pattern.substring(2).removeSuffix("^").removeSuffix("|")
            if (body.isEmpty() || body.any { !(it.isLetterOrDigit() || it == '.' || it == '-') } || !body.contains('.')) return null
            return body.lowercase().removePrefix("www.")
        }

        private fun bestToken(pattern: String): String? {
            val p = pattern.lowercase()
            var best: String? = null
            var start = -1
            fun consider(s: Int, e: Int) {
                if (e - s < 3) return
                val before = if (s > 0) p[s - 1] else ' '
                val after = if (e < p.length) p[e] else ' '
                if (before == '*' || after == '*') return
                val t = p.substring(s, e)
                if (t in commonTokens) return
                if (best == null || t.length > best!!.length) best = t
            }
            for (i in p.indices) {
                val c = p[i]
                val word = c in 'a'..'z' || c in '0'..'9'
                if (word && start < 0) start = i
                if (!word && start >= 0) { consider(start, i); start = -1 }
            }
            if (start >= 0) consider(start, p.length)
            return best
        }

        private val commonTokens = setOf("http", "https", "www", "com", "net", "org", "html", "php")

        fun build(): AdBlocker {
            val badHosts = bad.mapNotNull { simpleHost(it) }.toSet()
            return AdBlocker(
                blockedHosts = blockedHosts - badHosts,
                allowedHosts = allowedHosts,
                blockRules = RuleIndex(block, blockLoose),
                exceptionRules = RuleIndex(except, exceptLoose),
                popupRules = RuleIndex(popup, popupLoose),
                documentAllowHosts = documentAllow,
                noCosmeticHosts = noCosmetic,
                noGenericCosmeticHosts = noGeneric,
                genericHide = genericHide.toList(),
                domainHide = domainHide,
                genericHideExceptions = genericExceptions,
                domainHideExceptions = domainExceptions,
            )
        }
    }
}
