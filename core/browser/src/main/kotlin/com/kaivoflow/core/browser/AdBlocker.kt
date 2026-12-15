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
 * Network, cosmetic and scriptlet content blocker for real-world filter lists, built to read the same lists Brave's
 * Shields use (uBlock Origin's, EasyList, EasyPrivacy, Brave's own) the way Brave's engine does.
 *
 * Understands:
 *  - hosts files (`0.0.0.0 ads.example.com`) and plain domain lists
 *  - the `!#if env_mobile … !#else … !#endif` preprocessor (evaluated as a Chromium phone browser)
 *  - Adblock syntax: `||host^`, `|https://`, `*` and `^` wildcards, `/regex/`, `@@` exceptions
 *  - options: `third-party`/`1p`/`3p`, `domain=`/`from=` (with `site.*` entities), `to=`, types, `popup`, `document`,
 *    `elemhide`/`generichide`, `match-case`, `badfilter`, `important`, `redirect=`, `redirect-rule=`, `removeparam=`;
 *    rules needing features a WebView cannot honour (`csp=`, `header=`, `method=`…) are skipped instead of half-applied
 *  - cosmetic rules: `##selector`, `site.com##selector`, `site.*##selector`, `#@#` exceptions, `:style()`
 *  - procedural cosmetics (`:has-text`, `:upward`, `:remove()`, `:matches-css`…), run by a small engine in the page
 *  - scriptlets: `site.com##+js(name, args…)`, `#@#+js(…)` and `#@#+js()` exceptions; `trusted-` ones only from
 *    trusted lists
 *
 * Matching is indexed by the longest literal token of each rule, so a request is checked against a handful
 * of candidates instead of tens of thousands of patterns. Patterns compile to regex lazily, on first use.
 */
class AdBlocker private constructor(
    private val blockedHosts: Set<String>,
    private val allowedHosts: Set<String>,
    private val blockRules: RuleIndex,
    private val exceptionRules: RuleIndex,
    private val importantRules: RuleIndex,
    private val redirectRules: RuleIndex,
    private val popupRules: RuleIndex,
    private val documentAllowHosts: Set<String>,
    private val noCosmeticHosts: Set<String>,
    private val noGenericCosmeticHosts: Set<String>,
    private val genericHide: List<String>,
    private val domainHide: Map<String, List<String>>,
    private val domainStyle: Map<String, List<String>>,
    private val domainProcedural: Map<String, List<String>>,
    private val genericHideExceptions: Set<String>,
    private val domainHideExceptions: Map<String, Set<String>>,
    private val genericScriptlets: List<ScriptletRule>,
    private val domainScriptlets: Map<String, List<ScriptletRule>>,
    private val scriptletExceptions: Map<String, Set<String>>,
    private val genericRemoveParams: Set<String>,
    private val domainRemoveParams: Map<String, Set<String>>,
) {
    val ruleCount: Int get() = blockedHosts.size + blockRules.size + popupRules.size + importantRules.size
    val cosmeticCount: Int get() = genericHide.size + domainHide.values.sumOf { it.size } + domainProcedural.values.sumOf { it.size } + domainStyle.values.sumOf { it.size }
    val scriptletCount: Int get() = genericScriptlets.size + domainScriptlets.values.sumOf { it.size }

    private val cssCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 48
    }

    /**
     * True when a sub-resource request to [url], made by a page on [pageHost], should be dropped.
     * Pages on a host in [whitelist] (the person's own allow list) are never filtered.
     */
    fun shouldBlock(url: String, pageHost: String?, whitelist: Set<String> = emptySet(), types: Set<ResourceType>? = null): Boolean =
        check(url, pageHost, whitelist, types, aggressive = true) != BlockVerdict.Allow

    /**
     * What to do with a sub-resource request to [url] made by a page on [pageHost].
     *
     * `important` rules win over exceptions; exceptions win over blocks. In Standard mode ([aggressive] false) a
     * first-party request is only blocked by a rule that names the site (a `domain=` rule, or one from a list made
     * for first-party ads), so a site's own images and APIs keep working. A blocked request is answered with a
     * stand-in when a `redirect=` or `redirect-rule=` rule names one, so pages waiting for an ad script do not hang.
     */
    fun check(url: String, pageHost: String?, whitelist: Set<String> = emptySet(), types: Set<ResourceType>? = null, aggressive: Boolean = false): BlockVerdict {
        val host = UrlResolver.hostOf(url) ?: return BlockVerdict.Allow
        if (pageHost != null && (isListed(pageHost, whitelist) || matchesHost(pageHost, documentAllowHosts))) return BlockVerdict.Allow
        val thirdParty = pageHost != null && baseDomain(pageHost) != baseDomain(host)
        val lower = url.lowercase()
        val req = Req(url, lower, tokenize(lower), pageHost, host, thirdParty, types)
        importantRules.find(req)?.let { return verdict(it, req) }
        if (matchesHost(host, allowedHosts)) return BlockVerdict.Allow
        if (exceptionRules.find(req) != null) return BlockVerdict.Allow
        if ((thirdParty || aggressive || pageHost == null) && matchesHost(host, blockedHosts)) return redirectFor(req) ?: BlockVerdict.Block
        val rule = blockRules.find(req) { r -> thirdParty || aggressive || pageHost == null || r.siteSpecific } ?: return BlockVerdict.Allow
        return verdict(rule, req)
    }

    /** Why [check] answers the way it does for [url]: the verdict and the rule (or list entry) behind it. */
    data class Explanation(val verdict: BlockVerdict, val rule: String?, val reason: String)

    /** The same decision as [check], with the rule that made it, for the request log ("blocked by ||ads.com^"). */
    fun explain(url: String, pageHost: String?, whitelist: Set<String> = emptySet(), types: Set<ResourceType>? = null, aggressive: Boolean = false): Explanation {
        val host = UrlResolver.hostOf(url) ?: return Explanation(BlockVerdict.Allow, null, "Not a web address")
        if (pageHost != null && isListed(pageHost, whitelist)) return Explanation(BlockVerdict.Allow, null, "Shields are down on $pageHost")
        if (pageHost != null && matchesHost(pageHost, documentAllowHosts)) return Explanation(BlockVerdict.Allow, null, "The lists allow everything on $pageHost")
        val thirdParty = pageHost != null && baseDomain(pageHost) != baseDomain(host)
        val lower = url.lowercase()
        val req = Req(url, lower, tokenize(lower), pageHost, host, thirdParty, types)
        importantRules.find(req)?.let { return Explanation(verdict(it, req), it.describe(), "Important rule: wins over exceptions") }
        if (matchesHost(host, allowedHosts)) return Explanation(BlockVerdict.Allow, "@@||${parents(host).first { it in allowedHosts }}^", "Exception for this host")
        exceptionRules.find(req)?.let { return Explanation(BlockVerdict.Allow, "@@" + it.describe(), "Exception rule") }
        if ((thirdParty || aggressive || pageHost == null) && matchesHost(host, blockedHosts)) {
            return Explanation(redirectFor(req) ?: BlockVerdict.Block, "||${parents(host).first { it in blockedHosts }}^", if (thirdParty) "Third-party tracker or ad host" else "Ad host (aggressive)")
        }
        val rule = blockRules.find(req) { r -> thirdParty || aggressive || pageHost == null || r.siteSpecific }
            ?: return Explanation(BlockVerdict.Allow, null, if (!thirdParty && !aggressive && blockRules.find(req) != null) "A rule matches, but Standard mode lets first-party requests through" else "No rule matches")
        return Explanation(verdict(rule, req), rule.describe(), if (thirdParty) "Third-party request" else "Rule names this site")
    }

    private fun verdict(rule: NetworkRule, req: Req): BlockVerdict =
        rule.redirect?.let { BlockVerdict.Redirect(it) } ?: redirectFor(req) ?: BlockVerdict.Block

    private fun redirectFor(req: Req): BlockVerdict? =
        if (redirectRules.size == 0) null else redirectRules.find(req)?.redirect?.let { BlockVerdict.Redirect(it) }

    /** True when a new window/tab opened by a page on [openerHost] and landing on [url] is an ad pop-up. */
    fun shouldBlockPopup(url: String, openerHost: String?, whitelist: Set<String> = emptySet()): Boolean {
        val host = UrlResolver.hostOf(url) ?: return false
        if (openerHost != null && (isListed(openerHost, whitelist) || matchesHost(openerHost, documentAllowHosts))) return false
        if (matchesHost(host, allowedHosts)) return false
        val lower = url.lowercase()
        val thirdParty = openerHost != null && baseDomain(openerHost) != baseDomain(host)
        val req = Req(url, lower, tokenize(lower), openerHost, host, thirdParty, null)
        if (exceptionRules.find(req) != null) return false
        if (matchesHost(host, blockedHosts)) return true
        return popupRules.find(req) != null
    }

    /**
     * True when navigating the whole page to [url] should be refused because it is an ad server
     * (used only for navigations the person did not start with a tap, i.e. redirects and scripted jumps).
     */
    fun isAdServer(url: String): Boolean {
        val host = UrlResolver.hostOf(url) ?: return false
        return !matchesHost(host, allowedHosts) && matchesHost(host, blockedHosts)
    }

    /** CSS that hides ad elements on [host]: one `display:none` rule per group of selectors, then `:style()` rules. */
    fun cosmeticCss(host: String?): String {
        if (host == null || matchesHost(host, noCosmeticHosts) || matchesHost(host, documentAllowHosts)) return ""
        synchronized(cssCache) { cssCache[host]?.let { return it } }
        val exceptions = exceptionsFor(host)
        val keys = domainKeys(host)
        val selectors = ArrayList<String>()
        keys.forEach { d -> domainHide[d]?.let { list -> list.filterTo(selectors) { it !in exceptions } } }
        if (!matchesHost(host, noGenericCosmeticHosts)) genericHide.filterTo(selectors) { it !in exceptions }
        // Groups of selectors: one invalid selector only disables its own group, not the whole sheet.
        val sb = StringBuilder(selectors.distinct().chunked(40).joinToString("\n") { group -> group.joinToString(",") + "{display:none!important}" })
        keys.forEach { d -> domainStyle[d]?.forEach { rule -> if (rule !in exceptions) sb.append('\n').append(styleCss(rule)) } }
        val css = sb.toString()
        synchronized(cssCache) { cssCache[host] = css }
        return css
    }

    /** Procedural cosmetic rules for [host] (`div:has-text(Sponsored)`, `…:remove()`…), run by the page engine. */
    fun procedural(host: String?): List<String> {
        if (host == null || matchesHost(host, noCosmeticHosts) || matchesHost(host, documentAllowHosts)) return emptyList()
        val exceptions = exceptionsFor(host)
        return domainKeys(host).flatMap { domainProcedural[it].orEmpty() }.filter { it !in exceptions }.distinct()
    }

    /** The scriptlets to run on pages of [host], minus the ones an exception switches off there. */
    fun scriptlets(host: String?): List<ScriptletCall> {
        if (host == null || matchesHost(host, documentAllowHosts)) return emptyList()
        val keys = domainKeys(host)
        val off = HashSet<String>()
        keys.forEach { scriptletExceptions[it]?.let(off::addAll) }
        scriptletExceptions[""]?.let(off::addAll)
        if ("" in off) return emptyList() // `#@#+js()`: every scriptlet off on this site
        val out = LinkedHashMap<String, ScriptletCall>()
        fun take(r: ScriptletRule) {
            if (r.excludes.isNotEmpty() && keys.any { it in r.excludes }) return
            if (r.key in off) return
            out.putIfAbsent(r.key, r.call)
        }
        keys.forEach { d -> domainScriptlets[d]?.forEach(::take) }
        genericScriptlets.forEach(::take)
        return out.values.toList()
    }

    /** Query parameters the lists' `removeparam` rules strip on [host]. */
    fun removeParams(host: String): Set<String> {
        if (genericRemoveParams.isEmpty() && domainRemoveParams.isEmpty()) return emptySet()
        val out = HashSet(genericRemoveParams)
        domainKeys(host).forEach { domainRemoveParams[it]?.let(out::addAll) }
        return out
    }

    private fun exceptionsFor(host: String): Set<String> {
        val exceptions = HashSet<String>(genericHideExceptions)
        domainKeys(host).forEach { domainHideExceptions[it]?.let(exceptions::addAll) }
        return exceptions
    }

    private fun styleCss(rule: String): String {
        // "selector:style(decl)" -> "selector{decl}", every declaration made !important like a user stylesheet.
        val at = rule.lastIndexOf(":style(")
        val sel = rule.substring(0, at)
        val decl = rule.substring(at + 7).removeSuffix(")").split(';').map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(";") { if (it.contains("!important")) it else "$it !important" }
        return "$sel{$decl}"
    }

    /** One list's text and how far it is trusted. */
    class Source(val text: String, val trusted: Boolean = false, val firstParty: Boolean = false)

    /** One `##+js()` rule: the call, the sites it must not run on, and a key used to match exceptions. */
    internal class ScriptletRule(val call: ScriptletCall, val excludes: Set<String>) {
        val key: String = scriptletKey(call.resourceName, call.args)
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

        /** Builds one blocker from lists with their trust: `trusted-` scriptlets only run from trusted ones. */
        fun buildSources(lists: List<Source>): AdBlocker {
            if (lists.size <= 1) return Builder().apply { lists.forEach { add(it.text, it.trusted, it.firstParty) } }.build()
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 6)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
            try {
                // Each list is prepared (preprocessor run, comments dropped) on its own core.
                val prepared = lists.sortedByDescending { it.text.length }
                    .map { src -> pool.submit(java.util.concurrent.Callable { src to Builder.prepare(src.text) }) }
                    .map { it.get() }
                // `$badfilter` lines cancel a rule in any list, whichever list is read first.
                val badMark = Regex("[$,]badfilter")
                val bad = HashSet<String>()
                prepared.forEach { (_, prep) -> prep.first.forEach { l -> if (l.contains("badfilter") && badMark.containsMatchIn(l)) bad += l.replace(badMark, "") } }
                // Then the lines are read in slices on every core (lines are independent after the preprocessor) and joined.
                val total = prepared.sumOf { it.second.first.size }.coerceAtLeast(1)
                val slice = (total / (threads * 2)).coerceAtLeast(5_000)
                val parts = prepared.flatMap { (src, prep) -> prep.first.chunked(slice).map { Triple(src, it, prep.second) } }
                    .map { (src, lines, hostsStyle) -> pool.submit(java.util.concurrent.Callable { Builder().also { it.bad += bad }.addLines(lines, hostsStyle, src.trusted, src.firstParty) }) }
                    .map { it.get() }
                val first = parts.first()
                parts.drop(1).forEach(first::merge)
                return first.build()
            } finally {
                pool.shutdown()
            }
        }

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

        /**
         * The keys site-specific rules for [host] are filed under: the host and its parent domains, and their
         * "entity" forms (`m.youtube.co.in` also matches rules for `m.youtube.*` and `youtube.*`).
         */
        internal fun domainKeys(host: String): List<String> {
            val ps = sequence {
                var h = host.lowercase().trimEnd('.')
                while (true) {
                    yield(h)
                    val dot = h.indexOf('.')
                    if (dot < 0) break
                    h = h.substring(dot + 1)
                    if (!h.contains('.')) break
                }
            }.toList()
            val base = baseDomain(host)
            val suffix = base.substringAfter('.', "")
            if (suffix.isEmpty()) return ps
            val entities = ps.filter { it.endsWith(".$suffix") }.map { it.removeSuffix(suffix) + "*" }
            return ps + entities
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

        internal fun scriptletKey(resourceName: String, args: List<String>): String = (listOf(resourceName) + args).joinToString("\u0001")

        /**
         * Splits the inside of `+js(…)` into the scriptlet name and its arguments, the way uBlock Origin does:
         * commas separate, `\,` is a literal comma, and an argument wrapped in matching quotes loses them.
         */
        fun parseScriptlet(inner: String): Pair<String, List<String>>? {
            val parts = ArrayList<String>()
            val sb = StringBuilder()
            var i = 0
            var quote: Char? = null
            var atStart = true
            while (i < inner.length) {
                val c = inner[i]
                when {
                    c == '\\' && i + 1 < inner.length && (inner[i + 1] == ',' || quote != null && inner[i + 1] == quote) -> { sb.append(inner[i + 1]); i += 2; atStart = false; continue }
                    quote == null && atStart && (c == '\'' || c == '"' || c == '`') && sb.isBlank() -> { quote = c; sb.clear(); atStart = false }
                    quote != null && c == quote -> {
                        // A closing quote only counts before the comma (or the end) that ends the argument.
                        var j = i + 1
                        while (j < inner.length && inner[j] == ' ') j++
                        if (j >= inner.length || inner[j] == ',') { parts += sb.toString(); sb.clear(); quote = null; i = j + 1; atStart = true; continue }
                        sb.append(c)
                    }
                    quote == null && c == ',' -> { parts += sb.toString().trim(); sb.clear(); atStart = true }
                    else -> { if (!(atStart && c == ' ' && quote == null)) { sb.append(c); atStart = false } }
                }
                i++
            }
            if (quote != null) parts += (quote.toString() + sb.toString()).trim()
            else if (sb.isNotEmpty() || inner.trimEnd().endsWith(",")) parts += sb.toString().trim()
            val name = parts.firstOrNull()?.trim().orEmpty()
            if (name.isEmpty()) return null
            return name to parts.drop(1)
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
        /** `to=`: only requests to these hosts (empty: any); `~host` entries exclude. */
        val toInclude: Set<String> = emptySet(),
        val toExclude: Set<String> = emptySet(),
        /** `redirect=` / `redirect-rule=`: the stand-in resource to answer with. */
        val redirect: String? = null,
        /** True when the rule names the site it applies on (or comes from a first-party ad list): Standard mode honours it for first-party requests. */
        val siteSpecific: Boolean = false,
        /** The pattern is a regular expression (`/…/`). */
        private val isRegex: Boolean = false,
    ) {
        /** The rule written the way lists write it (pattern and its main options), for logs. */
        fun describe(): String = buildString {
            append(if (isRegex) "/$source/" else source)
            val opts = buildList {
                if (thirdParty == true) add("third-party"); if (thirdParty == false) add("first-party")
                types.forEach { add(it.name.lowercase()) }
                if (includeDomains.isNotEmpty() || excludeDomains.isNotEmpty()) add("domain=" + (includeDomains.take(3) + excludeDomains.take(2).map { "~$it" }).joinToString("|") + if (includeDomains.size + excludeDomains.size > 5) "|…" else "")
                redirect?.let { add("redirect=$it") }
            }
            if (opts.isNotEmpty()) append('$').append(opts.joinToString(","))
        }

        /** The longest piece of text every match must contain: a cheap check that skips the regex for most requests. */
        private val literal: String? = if (isRegex) null else {
            val body = (if (matchCase) source else source.lowercase()).removePrefix("||").removePrefix("|").removeSuffix("|")
            body.split('*', '^').maxByOrNull { it.length }?.takeIf { it.length >= 2 }
        }

        private val regex: Regex? by lazy {
            runCatching { if (isRegex) Regex(source, if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)) else compile(source, matchCase) }.getOrNull()
        }

        fun matches(q: Req): Boolean {
            if (thirdParty != null && thirdParty != q.thirdParty) return false
            // A rule for frames only must not block the page's own styles and scripts (and so on for each type).
            val possible = q.types
            if (possible != null) {
                if (types.isNotEmpty() && possible.none { it in types }) return false
                if (notTypes.isNotEmpty() && possible.all { it in notTypes }) return false
            }
            if (includeDomains.isNotEmpty() && q.pageKeys.none { it in includeDomains }) return false
            if (excludeDomains.isNotEmpty() && q.pageKeys.any { it in excludeDomains }) return false
            if (toInclude.isNotEmpty() && q.requestKeys.none { it in toInclude }) return false
            if (toExclude.isNotEmpty() && q.requestKeys.any { it in toExclude }) return false
            val text = if (matchCase || isRegex) q.url else q.lower
            if (literal != null && !text.contains(literal)) return false
            val r = regex ?: return false
            return r.containsMatchIn(text)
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

    /** One request, with what every rule needs worked out once. */
    internal class Req(
        val url: String, val lower: String, val tokens: Set<String>, val pageHost: String?, val requestHost: String,
        val thirdParty: Boolean, val types: Set<ResourceType>?,
    ) {
        val pageKeys: List<String> = pageHost?.let { domainKeys(it) } ?: emptyList()
        val requestKeys: List<String> by lazy(LazyThreadSafetyMode.NONE) { domainKeys(requestHost) }
    }

    /**
     * Rules bucketed by their best literal token; rules without one but limited to some sites (`*$script,domain=…`)
     * are bucketed by those sites, so only the leftover truly generic ones are tried on every request.
     */
    internal class RuleIndex(
        private val byToken: Map<String, List<NetworkRule>>,
        private val byDomain: Map<String, List<NetworkRule>>,
        private val untokenized: List<NetworkRule>,
    ) {
        val size: Int = byToken.values.sumOf { it.size } + byDomain.values.sumOf { it.size } + untokenized.size

        fun find(q: Req, accept: (NetworkRule) -> Boolean = { true }): NetworkRule? {
            for (t in q.tokens) {
                val list = byToken[t] ?: continue
                for (r in list) if (r.matches(q) && accept(r)) return r
            }
            if (byDomain.isNotEmpty()) for (k in q.pageKeys) {
                val list = byDomain[k] ?: continue
                for (r in list) if (r.matches(q) && accept(r)) return r
            }
            for (r in untokenized) if (r.matches(q) && accept(r)) return r
            return null
        }
    }

    /** Collects one kind of rule while lists are read. */
    private class IndexBuilder {
        val byToken = HashMap<String, MutableList<NetworkRule>>()
        val byDomain = HashMap<String, MutableList<NetworkRule>>()
        val loose = ArrayList<NetworkRule>()
        fun add(rule: NetworkRule, token: String?) {
            when {
                token != null -> byToken.getOrPut(token) { ArrayList(2) } += rule
                // Counted once per site; a rule for several sites sits in each of their buckets.
                rule.includeDomains.isNotEmpty() -> rule.includeDomains.forEach { byDomain.getOrPut(it) { ArrayList(2) } += rule }
                else -> loose += rule
            }
        }
        fun build() = RuleIndex(byToken, byDomain, loose)
        fun merge(o: IndexBuilder) {
            o.byToken.forEach { (k, v) -> byToken.getOrPut(k) { ArrayList(v.size) } += v }
            o.byDomain.forEach { (k, v) -> byDomain.getOrPut(k) { ArrayList(v.size) } += v }
            loose += o.loose
        }
    }

    /**
     * uBlock Origin's list preprocessor: keeps the lines meant for this browser. Conditions are evaluated as a
     * Chromium-based phone browser with uBlock-compatible features (what Brave reports on Android).
     */
    internal object Preprocessor {
        private val TRUE = setOf("env_chromium", "env_mobile", "ext_ublock", "cap_user_stylesheet")

        fun filter(lines: Sequence<String>): Sequence<String> = sequence {
            // Each open block: (was the outside active, is this branch active).
            val stack = ArrayList<Pair<Boolean, Boolean>>()
            fun active() = stack.isEmpty() || stack.last().second
            for (line in lines) {
                when {
                    line.startsWith("!#if ") -> { val outer = active(); stack += outer to (outer && eval(line.substring(5).trim())) }
                    line.startsWith("!#else") -> if (stack.isNotEmpty()) { val (outer, on) = stack.removeAt(stack.size - 1); stack += outer to (outer && !on) }
                    line.startsWith("!#endif") -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                    active() -> yield(line)
                }
            }
        }

        /** `!`, `&&`, `||` and brackets over feature names; unknown names are false. */
        fun eval(expr: String): Boolean {
            val tokens = Regex("""\s*(\(|\)|!|&&|\|\||[A-Za-z0-9_]+)""").findAll(expr).map { it.groupValues[1] }.toList()
            var pos = 0
            fun or(): Boolean {
                fun unary(): Boolean {
                    val t = tokens.getOrNull(pos++) ?: return false
                    return when (t) {
                        "!" -> !unary()
                        "(" -> { val v = or(); if (tokens.getOrNull(pos) == ")") pos++; v }
                        else -> t in TRUE
                    }
                }
                fun and(): Boolean { var v = unary(); while (tokens.getOrNull(pos) == "&&") { pos++; val r = unary(); v = v && r }; return v }
                var v = and()
                while (tokens.getOrNull(pos) == "||") { pos++; val r = and(); v = v || r }
                return v
            }
            return runCatching { or() }.getOrDefault(false)
        }
    }

    private class Builder {
        companion object {
            private val hostLineRe = Regex("^(0\\.0\\.0\\.0|127\\.0\\.0\\.1|::1?|::)\\s+([^\\s#]+)")
            private val plainDomainRe = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")

            /** The lines of a list that apply here (preprocessor run, comments dropped), and whether it is a hosts file. */
            fun prepare(text: String): Pair<List<String>, Boolean> {
                val lines = Preprocessor.filter(text.lineSequence().map { it.trim() })
                    .filter { it.isNotEmpty() && !it.startsWith("!") && !it.startsWith("[") && !it.startsWith("#") || it.startsWith("##") || it.startsWith("#@#") || it.startsWith("#?#") }
                    .toList()
                // Lists that are mostly hosts/plain domains treat bare domains as hosts; Adblock lists treat them as patterns.
                val sample = lines.take(300)
                val hostsStyle = sample.isNotEmpty() && sample.count { hostLineRe.containsMatchIn(it) || plainDomainRe.matches(it.lowercase()) } > sample.size * 0.6
                return lines to hostsStyle
            }
        }

        val blockedHosts = HashSet<String>()
        val allowedHosts = HashSet<String>()
        val block = IndexBuilder()
        val except = IndexBuilder()
        val important = IndexBuilder()
        val redirects = IndexBuilder()
        val popup = IndexBuilder()
        val documentAllow = HashSet<String>()
        val noCosmetic = HashSet<String>()
        val noGeneric = HashSet<String>()
        val genericHide = LinkedHashSet<String>()
        val domainHide = HashMap<String, MutableList<String>>()
        val domainStyle = HashMap<String, MutableList<String>>()
        val domainProcedural = HashMap<String, MutableList<String>>()
        val genericExceptions = HashSet<String>()
        val domainExceptions = HashMap<String, MutableSet<String>>()
        val genericScriptlets = ArrayList<ScriptletRule>()
        val domainScriptlets = HashMap<String, MutableList<ScriptletRule>>()
        val scriptletExceptions = HashMap<String, MutableSet<String>>()
        val genericRemoveParams = HashSet<String>()
        val domainRemoveParams = HashMap<String, MutableSet<String>>()
        val bad = HashSet<String>()

        /** Whether the list being read may use `trusted-` scriptlets, and whether its rules target first-party ads. */
        private var trusted = false
        private var firstParty = false

        private val hostLine = Regex("^(0\\.0\\.0\\.0|127\\.0\\.0\\.1|::1?|::)\\s+([^\\s#]+)")
        private val plainDomain = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")
        private val unsupported = setOf("csp", "replace", "rewrite", "header", "permissions", "urltransform", "uritransform", "urlskip",
            "cookie", "stealth", "jsonprune", "hls", "removeheader", "network", "app", "extension", "method", "denyallow", "ipaddress", "inline-script", "inline-font")
        private val procedural = listOf(":has-text(", ":-abp-contains(", ":-abp-has(", ":upward(", ":xpath(", ":matches-css(", ":matches-css-before(",
            ":matches-css-after(", ":min-text-length(", ":watch-attr(", ":matches-attr(", ":matches-path(", ":matches-prop(", ":matches-media(",
            ":remove()", ":remove-attr(", ":remove-class(", ":others(", ":shadow(", ":nth-ancestor(", ":contains(")

        fun add(text: String, trusted: Boolean = false, firstParty: Boolean = false): Builder {
            val (lines, hostsStyle) = prepare(text)
            return addLines(lines, hostsStyle, trusted, firstParty)
        }

        fun addLines(lines: List<String>, hostsStyle: Boolean, trusted: Boolean, firstParty: Boolean): Builder {
            this.trusted = trusted
            this.firstParty = firstParty
            lines.forEach { line -> runCatching { addLine(line, hostsStyle) } }
            this.trusted = false
            this.firstParty = false
            return this
        }

        private fun addLine(line: String, hostsStyle: Boolean) {
            if (line.startsWith("!") || line.startsWith("[")) return
            hostLine.find(line)?.let { m ->
                val host = m.groupValues[2].lowercase()
                if (host.contains('.') && host != "localhost" && host != "0.0.0.0") blockedHosts += host.removePrefix("www.")
                return
            }
            // Cosmetic and scriptlet rules (AdGuard-only syntaxes are left out).
            if (line.contains("#$#") || line.contains("#%#") || line.contains("#@$#") || line.contains("#@%#") || line.contains("\$\$")) return
            line.indexOf("#@?#").takeIf { it >= 0 }?.let { cosmetic(line.substring(0, it), line.substring(it + 4), exception = true); return }
            line.indexOf("#@#").takeIf { it >= 0 }?.let { cosmetic(line.substring(0, it), line.substring(it + 3), exception = true); return }
            line.indexOf("#?#").takeIf { it >= 0 }?.let { cosmetic(line.substring(0, it), line.substring(it + 3), exception = false); return }
            line.indexOf("##").takeIf { it >= 0 }?.let { cosmetic(line.substring(0, it), line.substring(it + 2), exception = false); return }
            if (line.startsWith("#")) return

            if (hostsStyle && plainDomain.matches(line.lowercase())) { blockedHosts += line.lowercase().removePrefix("www."); return }
            network(line)
        }

        /** Splits a cosmetic rule's domain part into the sites it is for and the ones it is not. */
        private fun domains(part: String): Pair<List<String>, List<String>>? {
            if (part.startsWith("/")) return null // regex domains are not supported
            val all = part.split(',').map { it.trim().lowercase().removeSuffix(">>") }.filter { it.isNotEmpty() }
            if (all.any { it.removePrefix("~").contains('*') && !it.endsWith(".*") }) return null
            val includes = all.filterNot { it.startsWith("~") }
            val excludes = all.filter { it.startsWith("~") }.map { it.removePrefix("~") }
            return includes to excludes
        }

        private fun cosmetic(domainsPart: String, selector: String, exception: Boolean) {
            if (selector.isBlank() || selector.startsWith("^")) return
            val (includes, excludes) = domains(domainsPart) ?: return
            if (selector.startsWith("+js(")) { scriptlet(includes, excludes, selector, exception); return }
            val proc = procedural.any { selector.contains(it) }
            val style = !proc && selector.contains(":style(")
            if (exception) {
                if (includes.isEmpty()) genericExceptions += selector
                else includes.forEach { domainExceptions.getOrPut(it) { HashSet() } += selector }
                return
            }
            when {
                proc || style -> {
                    // Procedural and style rules are site-specific in practice; generic ones are skipped for speed.
                    if (includes.isEmpty()) return
                    val map = if (proc) domainProcedural else domainStyle
                    includes.forEach { d -> map.getOrPut(d) { ArrayList() } += selector }
                    excludes.forEach { domainExceptions.getOrPut(it) { HashSet() } += selector }
                }
                includes.isEmpty() -> {
                    genericHide += selector
                    excludes.forEach { domainExceptions.getOrPut(it) { HashSet() } += selector }
                }
                else -> {
                    includes.forEach { d -> domainHide.getOrPut(d) { ArrayList() } += selector }
                    excludes.forEach { domainExceptions.getOrPut(it) { HashSet() } += selector }
                }
            }
        }

        private fun scriptlet(includes: List<String>, excludes: List<String>, selector: String, exception: Boolean) {
            val inner = selector.removePrefix("+js(").removeSuffix(")")
            if (exception) {
                // `site#@#+js()` switches every scriptlet off there; with a call, just that one.
                val key = if (inner.isBlank()) "" else parseScriptlet(inner)?.let { (n, a) -> scriptletKey(ScriptletCall(n, a, false).resourceName, a) } ?: return
                if (includes.isEmpty()) scriptletExceptions.getOrPut("") { HashSet() } += key
                else includes.forEach { scriptletExceptions.getOrPut(it) { HashSet() } += key }
                return
            }
            val (name, args) = parseScriptlet(inner) ?: return
            if (name.startsWith("trusted-") && !trusted) return
            val rule = ScriptletRule(ScriptletCall(name, args, trusted), excludes.toSet())
            if (includes.isEmpty()) genericScriptlets += rule
            else includes.forEach { d -> domainScriptlets.getOrPut(d) { ArrayList(2) } += rule }
        }

        private fun network(raw: String) {
            var line = raw
            val exception = line.startsWith("@@")
            if (exception) line = line.substring(2)
            var thirdParty: Boolean? = null
            val include = HashSet<String>()
            val exclude = HashSet<String>()
            val toInclude = HashSet<String>()
            val toExclude = HashSet<String>()
            var popupOnly = false
            var document = false
            var elemhide = false
            var generichide = false
            var matchCase = false
            var hasOtherType = false
            var isImportant = false
            var redirect: String? = null
            var redirectOnly = false
            var removeParam: String? = null
            val types = HashSet<ResourceType>()
            val notTypes = HashSet<ResourceType>()
            // A `/regex/` keeps any `$` inside it: options start only after the regex's closing slash.
            val dollar = line.lastIndexOf('$').takeIf { it >= 0 && (!line.startsWith("/") || it > line.lastIndexOf('/')) } ?: -1
            if (dollar >= 0) {
                val options = splitOptions(line.substring(dollar + 1))
                line = line.substring(0, dollar)
                for (opt in options) {
                    val o = opt.trim()
                    val lo = o.lowercase()
                    val name = lo.substringBefore('=')
                    when {
                        name in unsupported || name.startsWith("~") && name.removePrefix("~") in unsupported -> return
                        lo == "badfilter" -> { bad += raw.replace(Regex("[$,]badfilter"), ""); return }
                        lo == "third-party" || lo == "3p" || lo == "strict3p" -> thirdParty = true
                        lo == "~third-party" || lo == "1p" || lo == "first-party" || lo == "~3p" || lo == "strict1p" -> thirdParty = false
                        name == "domain" || name == "from" -> o.substringAfter('=').split('|').forEach { d ->
                            val v = d.trim().lowercase()
                            if (v.startsWith("/")) return // regex domains are not supported
                            if (v.startsWith("~")) exclude += v.removePrefix("~") else if (v.isNotBlank()) include += v
                        }
                        name == "to" -> o.substringAfter('=').split('|').forEach { d ->
                            val v = d.trim().lowercase()
                            if (v.startsWith("~")) toExclude += v.removePrefix("~") else if (v.isNotBlank()) toInclude += v
                        }
                        lo == "popup" -> popupOnly = true
                        lo == "document" || lo == "doc" -> document = true
                        lo == "elemhide" || lo == "ehide" -> elemhide = true
                        lo == "generichide" || lo == "ghide" -> generichide = true
                        lo == "match-case" -> matchCase = true
                        lo == "important" -> isImportant = true
                        lo == "all" -> Unit
                        name == "redirect" -> redirect = o.substringAfter('=').substringBefore(':')
                        name == "redirect-rule" -> { redirect = o.substringAfter('=').substringBefore(':'); redirectOnly = true }
                        lo == "empty" -> redirect = "empty"
                        lo == "mp4" -> redirect = "noop-1s.mp4"
                        name == "removeparam" || name == "queryprune" -> removeParam = o.substringAfter('=', "")
                        ResourceType.fromOption(lo) != null -> { hasOtherType = true; types += ResourceType.fromOption(lo)!! }
                        lo.startsWith("~") -> ResourceType.fromOption(lo.removePrefix("~"))?.let { notTypes += it }
                        else -> Unit
                    }
                }
            }
            if (raw in bad) return
            val isRegexPattern = line.length > 2 && line.startsWith("/") && line.endsWith("/")
            if (line.isEmpty() && removeParam == null || line == "|" || line == "||") return

            // `removeparam`: only plain names, applied to the address of pages before they open.
            if (removeParam != null) {
                if (exception || removeParam.isEmpty() || removeParam.startsWith("/") || removeParam.startsWith("~") || removeParam.contains('|')) return
                val host = simpleHost(line)
                when {
                    include.isNotEmpty() -> include.forEach { domainRemoveParams.getOrPut(it) { HashSet() } += removeParam }
                    host != null -> domainRemoveParams.getOrPut(host) { HashSet() } += removeParam
                    line.isEmpty() || line == "*" -> genericRemoveParams += removeParam
                }
                return
            }
            if (line == "*" && include.isEmpty()) return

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

            val simple = if (isRegexPattern) null else simpleHost(line)
            if (simple != null && thirdParty == null && include.isEmpty() && exclude.isEmpty() && toInclude.isEmpty() && toExclude.isEmpty() &&
                !popupOnly && !matchCase && types.isEmpty() && notTypes.isEmpty() && !isImportant && redirect == null) {
                if (exception) allowedHosts += simple else blockedHosts += simple
                return
            }
            val pattern = if (isRegexPattern) line.substring(1, line.length - 1) else line
            val rule = NetworkRule(pattern, matchCase, thirdParty, include, exclude, types, notTypes, toInclude, toExclude, redirect,
                // Standard mode still blocks first-party requests that a rule aims at on purpose: one limited to some
                // sites, one marked first-party, one anchored to a host name, or one from a first-party ad list.
                siteSpecific = include.isNotEmpty() || firstParty || thirdParty == false || line.startsWith("||"), isRegex = isRegexPattern)
            val token = if (isRegexPattern) regexToken(pattern) else bestToken(line)
            if (isRegexPattern && token == null) return // an unindexed regex would run on every request: too slow
            when {
                exception -> except
                redirectOnly -> redirects
                isImportant -> important
                popupOnly -> popup
                else -> block
            }.add(rule, token)
        }

        /** Options are comma-separated, but a `/regex/` value (removeparam=, domain=) may hold commas of its own. */
        private fun splitOptions(s: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var inRegex = false
            for (i in s.indices) {
                val c = s[i]
                val prev = if (i > 0) s[i - 1] else ','
                when {
                    !inRegex && c == '/' && (prev == '=' || prev == '|') -> inRegex = true
                    inRegex && c == '/' && prev != '\\' -> inRegex = false
                }
                if (c == ',' && !inRegex) { out += sb.toString(); sb.clear() } else sb.append(c)
            }
            out += sb.toString()
            return out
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

        /**
         * A literal word every match of regex [re] must contain, to index the rule by. Only words outside groups,
         * classes and alternations, not followed by an optional/repeat mark, and not made of escapes count.
         */
        private fun regexToken(re: String): String? {
            if (re.contains('|')) return null
            var best: String? = null
            var depth = 0
            var i = 0
            val sb = StringBuilder()
            fun flush(nextIsQuantifier: Boolean) {
                val t = sb.toString().lowercase()
                if (!nextIsQuantifier && depth == 0 && t.length >= 3 && t !in commonTokens && (best == null || t.length > best!!.length)) best = t
                sb.clear()
            }
            while (i < re.length) {
                val c = re[i]
                when {
                    c == '\\' -> { flush(false); i += 2; continue }
                    c == '[' -> { flush(false); val end = re.indexOf(']', i + 1); i = if (end < 0) re.length else end + 1; continue }
                    c == '(' -> { flush(false); depth++ }
                    c == ')' -> { flush(false); depth = (depth - 1).coerceAtLeast(0) }
                    c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' -> sb.append(c)
                    else -> {
                        val quant = c == '?' || c == '*' || c == '{'
                        if (quant && sb.isNotEmpty()) sb.setLength(sb.length - 1) // the last character is optional
                        flush(false)
                    }
                }
                i++
            }
            flush(false)
            return best
        }

        private val commonTokens = setOf("http", "https", "www", "com", "net", "org", "html", "php")

        /** Takes in everything [o] read (used to join lists read in parallel). */
        fun merge(o: Builder) {
            blockedHosts += o.blockedHosts; allowedHosts += o.allowedHosts
            block.merge(o.block); except.merge(o.except); important.merge(o.important); redirects.merge(o.redirects); popup.merge(o.popup)
            documentAllow += o.documentAllow; noCosmetic += o.noCosmetic; noGeneric += o.noGeneric
            genericHide += o.genericHide
            fun <T> join(into: HashMap<String, MutableList<T>>, from: Map<String, MutableList<T>>) = from.forEach { (k, v) -> into.getOrPut(k) { ArrayList(v.size) } += v }
            fun joinSets(into: HashMap<String, MutableSet<String>>, from: Map<String, MutableSet<String>>) = from.forEach { (k, v) -> into.getOrPut(k) { HashSet() } += v }
            join(domainHide, o.domainHide); join(domainStyle, o.domainStyle); join(domainProcedural, o.domainProcedural)
            genericExceptions += o.genericExceptions; joinSets(domainExceptions, o.domainExceptions)
            genericScriptlets += o.genericScriptlets; join(domainScriptlets, o.domainScriptlets); joinSets(scriptletExceptions, o.scriptletExceptions)
            genericRemoveParams += o.genericRemoveParams; joinSets(domainRemoveParams, o.domainRemoveParams)
            bad += o.bad
        }

        fun build(): AdBlocker {
            val badHosts = bad.mapNotNull { simpleHost(it) }.toSet()
            return AdBlocker(
                blockedHosts = blockedHosts - badHosts,
                allowedHosts = allowedHosts,
                blockRules = block.build(),
                exceptionRules = except.build(),
                importantRules = important.build(),
                redirectRules = redirects.build(),
                popupRules = popup.build(),
                documentAllowHosts = documentAllow,
                noCosmeticHosts = noCosmetic,
                noGenericCosmeticHosts = noGeneric,
                genericHide = genericHide.toList(),
                domainHide = domainHide,
                domainStyle = domainStyle,
                domainProcedural = domainProcedural,
                genericHideExceptions = genericExceptions,
                domainHideExceptions = domainExceptions,
                genericScriptlets = genericScriptlets,
                domainScriptlets = domainScriptlets,
                scriptletExceptions = scriptletExceptions,
                genericRemoveParams = genericRemoveParams,
                domainRemoveParams = domainRemoveParams,
            )
        }
    }
}
