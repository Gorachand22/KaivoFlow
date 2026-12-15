package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/**
 * Every switch the integrated browser has, in one immutable value.
 *
 * Grouped the same way the Browser settings tab shows them. Defaults are the safe, sensible choice; a missing
 * field in stored JSON falls back to the default here, so adding a setting never breaks an old install.
 */
@Serializable
data class BrowserSettings(
    // General
    val searchEngine: SearchEngine = SearchEngine.Google,
    val incognitoSearchEngine: SearchEngine = SearchEngine.DuckDuckGo,
    val searchSuggestions: Boolean = true,
    val homepage: String = HOMEPAGE_START,
    val restoreTabs: Boolean = true,
    val openLinksInBackground: Boolean = false,
    val askBeforeNewTab: Boolean = false,
    val pullToRefresh: Boolean = true,
    val selectUrlOnFocus: Boolean = true,
    val swipeAddressBarToSwitchTabs: Boolean = true,
    val showTabClosedUndo: Boolean = true,
    val backAction: BackAction = BackAction.CloseTabThenBrowser,

    // Downloads
    val downloadFolder: String = DEFAULT_DOWNLOAD_FOLDER,
    val sortByType: Boolean = true,
    val useWebpageTitleAsFileName: Boolean = true,
    val skipDownloadEditor: Boolean = false,
    val wifiOnlyDownloads: Boolean = false,
    val notifyOnDownloadComplete: Boolean = true,
    /** Downloads pause below this battery level unless charging; 0 = never. */
    val minBatteryPercent: Int = 0,
    /** Downloads that failed because the network dropped start again when it is back. */
    val autoResumeOnNetwork: Boolean = true,

    // Media capture
    val captureMedia: Boolean = true,
    val captureKinds: Set<MediaKind> = setOf(MediaKind.Video, MediaKind.Audio, MediaKind.Stream, MediaKind.Document, MediaKind.Archive),
    val customCaptureExtensions: String = "",
    val minCaptureSizeKb: Int = 0,
    val showCaptureBadgeAnimation: Boolean = true,

    // Content blocking
    val blockAds: Boolean = true,
    val blockPopups: PopupPolicy = PopupPolicy.AskAll,
    val adBlockWhitelist: Set<String> = emptySet(),
    val customBlockRules: String = "",
    val filterLists: List<FilterListConfig> = FilterListConfig.DEFAULTS,
    val cosmeticFiltering: Boolean = true,
    val blockAdRedirects: Boolean = true,
    val autoUpdateFilterLists: Boolean = true,
    /** Shields: Standard or Aggressive blocking (sites can choose their own). */
    val adBlockLevel: AdBlockLevel = AdBlockLevel.Standard,
    /** Shields: removes tracking parameters (fbclid, gclid…) from links before they open. */
    val stripTrackingParams: Boolean = true,
    /** Shields: skip tracker bounce links and go straight to where they lead (Brave's debouncing). */
    val debounceLinks: Boolean = true,
    /** Shields: open plain-http addresses over https first, falling back when a site has no https. */
    val httpsUpgrade: Boolean = true,
    /** Shields: open the publisher's own page instead of Google's AMP copy. */
    val deAmp: Boolean = true,
    /** Shields: offer a private tab for sensitive sites on Brave's Request-OTR list (abuse support and similar). */
    val requestOtr: Boolean = true,
    /** Proxy for pages: off, HTTP or SOCKS5, the server, and addresses that skip it (one per line). */
    val proxyMode: ProxyMode = ProxyMode.Off,
    val proxyHost: String = "",
    val proxyPort: Int = 0,
    val proxyBypass: String = "",
    /** YouTube: skip sponsored segments (SponsorBlock) and show dislike counts (Return YouTube Dislike). */
    val sponsorBlock: Boolean = true,
    val sponsorCategories: Set<String> = setOf("sponsor", "selfpromo", "interaction"),
    val showDislikes: Boolean = true,
    /** Tabs sheet layout: grid of cards or a vertical list. */
    val tabsAsList: Boolean = false,

    // Media mask (blur images and videos until tapped)
    val mediaMask: Boolean = true,
    val maskBlur: Int = 28,
    val maskExceptions: Set<String> = emptySet(),

    // Download engine
    val useBuiltInDownloader: Boolean = true,
    val maxConcurrentDownloads: Int = 3,
    val partsPerDownload: Int = 16,
    /**
     * Network engine for downloads: false = the standard one (one connection per part, fastest for big files),
     * true = Chrome's Cronet with HTTP/3 (QUIC), which can do better on weak or lossy mobile networks.
     */
    val cronetDownloads: Boolean = false,
    val speedLimitKbps: Int = 0,
    val retryLimit: Int = 5,
    val smartSplit: Boolean = true,
    val hlsVariant: HlsQuality = HlsQuality.Best,
    /** Streams (.ts pieces) are joined into a normal MP4 that every player and gallery opens. */
    val streamsToMp4: Boolean = true,
    /** Bear keeps yt-dlp current by itself (sites change often; an old yt-dlp stops finding videos). */
    val bearAutoUpdate: Boolean = true,
    /** Hawk records at this speed (the video plays muted and faster while recording). */
    /** 🦅 Hawk's recording speed: 0 = automatic (follows how fast the site delivers), else 1–16×. */
    val hawkSpeed: Int = 0,

    // Long-press menu & captured list
    val longPressOrder: List<String> = emptyList(),
    val longPressHidden: Set<String> = emptySet(),
    val captureSort: CaptureSort = CaptureSort.Default,

    // Scripts saved by older builds; moved into Site scripts on start, then cleared.
    val userScripts: List<UserScript> = emptyList(),

    // Per-site settings (JavaScript, desktop, permissions, zoom… for one site)
    val siteRules: List<SiteRule> = emptyList(),

    // Video & media
    val backgroundPlay: Boolean = false,
    val autoPictureInPicture: Boolean = true,
    /** Leaving the app (Home) keeps the browser open in a small floating window over other apps. */
    val floatOnLeave: Boolean = true,
    val videoGestures: Boolean = true,
    val seekSeconds: Int = 10,
    val autoplayMedia: Boolean = false,

    // Passwords
    val savePasswords: Boolean = true,
    val autofillPasswords: Boolean = true,
    val lockPasswords: Boolean = true,
    /** "Sign in as …" fills and presses the sign-in button in one tap. */
    val autoSubmitLogin: Boolean = true,
    val neverSavePasswordSites: Set<String> = emptySet(),

    // Tabs
    /** Tabs not opened for this many days are closed on start; 0 = never. */
    val closeInactiveTabsDays: Int = 0,
    val suggestCopiedLink: Boolean = true,

    // Automation
    /** Site scripts (and Chrome-extension content scripts) run on matching pages. */
    val siteScriptsEnabled: Boolean = true,

    // Privacy
    val blockThirdPartyCookies: Boolean = true,
    val enableCookies: Boolean = true,
    val incognitoCookies: Boolean = false,
    val doNotTrack: Boolean = true,
    val saveData: Boolean = false,
    val removeIdentifyingHeaders: Boolean = true,
    val preventWebRtcLeak: Boolean = false,
    /** Private tabs get their own cookie jar and storage, wiped when the last one closes. */
    val isolatePrivateTabs: Boolean = true,
    /** Makes the phone harder to fingerprint: each site sees its own noisy canvas, audio, hardware and screen details. */
    val fingerprintProtection: Boolean = true,
    /** Fingerprint details left real everywhere (the rest get per-site noise). */
    val fingerprintAllowed: Set<FingerprintApi> = emptySet(),
    /** Sites the internet provider blocks through DNS open anyway, via encrypted DNS (DNS-over-HTTPS). */
    val unblockWithSecureDns: Boolean = true,
    val ignoreSslErrors: Boolean = false,
    val safeBrowsing: Boolean = true,
    val clearCacheOnExit: Boolean = false,
    val clearHistoryOnExit: Boolean = false,
    val clearCookiesOnExit: Boolean = false,

    // Display
    val darkPages: DarkPages = DarkPages.FollowApp,
    val textZoom: Int = 100,
    val forceZoom: Boolean = false,
    val bottomAddressBar: Boolean = false,
    val fullscreenBrowsing: Boolean = false,
    val showTabNumber: Boolean = true,
    val wideViewport: Boolean = true,
    val overviewMode: Boolean = true,

    // Website permissions
    val cameraPermission: SitePermission = SitePermission.Ask,
    val microphonePermission: SitePermission = SitePermission.Ask,
    val locationPermission: SitePermission = SitePermission.Ask,
    val allowExternalApps: SitePermission = SitePermission.Ask,

    // Advanced
    val javaScript: Boolean = true,
    val blockImages: Boolean = false,
    val userAgent: UserAgentMode = UserAgentMode.Default,
    val customUserAgent: String = "",
    /** Search address with %s for the query, used when the search engine is "Custom". */
    val customSearchUrl: String = "",
    val desktopModePersistent: Boolean = false,
    val forceTextSelection: Boolean = false,
    val webViewDebugging: Boolean = false,
    val textEncoding: String = "UTF-8",
) {
    companion object {
        const val HOMEPAGE_START = "kaivo:start"
        /** A folder inside the phone's public Download directory. */
        const val DEFAULT_DOWNLOAD_FOLDER = "KaivoFlow"
    }
}

/**
 * A filter list subscription. Its text is downloaded and cached by the Android side. A list can be made of several
 * files ([extraUrls]), joined into one, like Brave's combined default lists. Only [trusted] lists may use the
 * `trusted-` scriptlets, which can rewrite what a page receives.
 */
@Serializable
data class FilterListConfig(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val builtIn: Boolean = true,
    val extraUrls: List<String> = emptyList(),
    val trusted: Boolean = false,
    val group: FilterGroup = FilterGroup.Custom,
    val summary: String = "",
) {
    val urls: List<String> get() = listOf(url) + extraUrls

    companion object {
        private const val UBO = "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/"
        private const val BRAVE = "https://raw.githubusercontent.com/brave/adblock-lists/master/"
        private const val EASY = "https://raw.githubusercontent.com/easylist/easylist/refs/heads/master/"

        /** Brave's default Shields lists, and the optional ones from its catalog that make sense on a phone. */
        val DEFAULTS = listOf(
            FilterListConfig(
                "brave-ads", "Default ad block filters", UBO + "filters.txt", trusted = true, group = FilterGroup.Default,
                summary = "uBlock filters, EasyList, badware, unbreak and Brave's own fixes (what blocks YouTube ads)",
                extraUrls = listOf(
                    UBO + "filters-2020.txt", UBO + "filters-2021.txt", UBO + "filters-2022.txt", UBO + "filters-2023.txt",
                    UBO + "filters-2024.txt", UBO + "filters-2025.txt", UBO + "filters-2026.txt", UBO + "filters-general.txt",
                    UBO + "badware.txt", UBO + "resource-abuse.txt", UBO + "unbreak.txt", UBO + "quick-fixes.txt", UBO + "ubo-link-shorteners.txt",
                    "https://easylist.to/easylist/easylist.txt",
                    "https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-agh-online.txt",
                    BRAVE + "brave-unbreak.txt", BRAVE + "brave-lists/brave-specific.txt", BRAVE + "brave-lists/brave-social.txt",
                    BRAVE + "brave-lists/brave-unbreak.txt", BRAVE + "brave-lists/brave-android-specific.txt", BRAVE + "brave-lists/brave-sugarcoat.txt",
                ),
            ),
            FilterListConfig(
                "brave-privacy", "Default privacy filters", "https://easylist.to/easylist/easyprivacy.txt", trusted = true, group = FilterGroup.Default,
                summary = "EasyPrivacy and uBlock privacy: trackers, analytics and beacons", extraUrls = listOf(UBO + "privacy.txt"),
            ),
            FilterListConfig(
                "brave-firstparty", "First-party ad filters", BRAVE + "brave-lists/brave-firstparty.txt", group = FilterGroup.Default,
                summary = "Ads that sites serve from their own domain", extraUrls = listOf(BRAVE + "brave-lists/brave-firstparty-regional.txt"),
            ),
            FilterListConfig(
                "cookie-notices", "Cookie notice blocker", "https://secure.fanboy.co.nz/fanboy-cookiemonster_ubo.txt", group = FilterGroup.Default,
                summary = "Rejects or hides cookie consent pop-ups",
                extraUrls = listOf(UBO + "annoyances-cookies.txt", BRAVE + "brave-lists/brave-cookie-specific.txt",
                    BRAVE + "brave-lists/brave-elc-resources.txt", BRAVE + "brave-lists/brave-cookie-notice-blocker-exceptions.txt"),
            ),
            FilterListConfig("app-promo", "Mobile app promo blocker", "https://secure.fanboy.co.nz/fanboy-mobile-notifications.txt", group = FilterGroup.Default,
                summary = "\"Open in app\" banners and pop-ups"),
            FilterListConfig("pgl", "Peter Lowe's ad servers", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext", group = FilterGroup.Default,
                summary = "A compact list of ad and tracking servers"),

            FilterListConfig("yt-shorts", "YouTube Shorts blocker", BRAVE + "brave-lists/yt-shorts.txt", enabled = false, group = FilterGroup.YouTube, summary = "Hides Shorts everywhere on YouTube"),
            FilterListConfig("yt-distracting", "YouTube distractions", BRAVE + "brave-lists/yt-distracting.txt", enabled = false, group = FilterGroup.YouTube, summary = "Hides comments, chips and other distracting parts (mobile site)"),
            FilterListConfig("yt-recommended", "YouTube recommendations", BRAVE + "brave-lists/yt-recommended.txt", enabled = false, group = FilterGroup.YouTube, summary = "Hides recommended videos (mobile site)"),
            FilterListConfig("yt-endscreen", "YouTube end-screen elements", EASY + "custom-lists/youtube-endscreen-elements.txt", enabled = false, group = FilterGroup.YouTube, summary = "Hides the cards and videos shown at the end"),
            FilterListConfig("yt-playables", "YouTube Playables", EASY + "custom-lists/youtube-playables.txt", enabled = false, group = FilterGroup.YouTube, summary = "Hides YouTube's games"),
            FilterListConfig("yt-membersonly", "YouTube members-only videos", EASY + "custom-lists/youtube-membersonly.txt", enabled = false, group = FilterGroup.YouTube, summary = "Hides videos only channel members can watch"),
            FilterListConfig("yt-autodubbed", "YouTube auto-dubbed videos", EASY + "custom-lists/youtube-autodubbed.txt", enabled = false, group = FilterGroup.YouTube, summary = "Hides machine-dubbed videos"),

            FilterListConfig("tracking-urls", "Tracking URL blocker", "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_17_TrackParam/filter.txt", enabled = false, group = FilterGroup.Annoyances, summary = "Removes many more tracking parameters from links"),
            FilterListConfig("annoyances", "Annoying distractions", "https://secure.fanboy.co.nz/fanboy-annoyance_ubo.txt", enabled = false, group = FilterGroup.Annoyances, summary = "Pop-ups, chat boxes and sticky bars"),
            FilterListConfig("newsletter", "Newsletter pop-ups", "https://secure.fanboy.co.nz/fanboy-newsletter.txt", enabled = false, group = FilterGroup.Annoyances, summary = "\"Subscribe\" boxes that cover the page"),
            FilterListConfig("social", "Social media widgets", "https://easylist-downloads.adblockplus.org/fanboy-social.txt", enabled = false, group = FilterGroup.Annoyances, summary = "Like and share buttons that track you"),
            FilterListConfig("ai-suggestions", "AI suggestions", EASY + "fanboy-addon/fanboy_ai_suggestions.txt", enabled = false, group = FilterGroup.Annoyances, summary = "AI summary boxes and prompts on sites"),

            FilterListConfig("indian", "IndianList (regional ads)", "https://easylist-downloads.adblockplus.org/indianlist.txt", enabled = false, group = FilterGroup.Regional, summary = "Ads on Indian sites, including Hindi"),
            FilterListConfig("adguard-base", "AdGuard Base", "https://filters.adtidy.org/extension/ublock/filters/2_without_easylist.txt", enabled = false, group = FilterGroup.Regional, summary = "AdGuard's main list, on top of EasyList"),
            FilterListConfig("stevenblack", "StevenBlack hosts (big)", "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts", enabled = false, group = FilterGroup.Regional, summary = "A large hosts file of ad and malware servers"),
        ) + BRAVE_CATALOG

        /** Lists older builds had, now part of a combined default list: id → the list that covers it. */
        val SUPERSEDED: Map<String, String> = mapOf(
            "easylist" to "brave-ads", "ubo-filters" to "brave-ads", "ubo-badware" to "brave-ads", "easyprivacy" to "brave-privacy",
        )

        /**
         * Brings a saved list set up to date: built-in lists take their current addresses and names (the person's
         * on/off choice is kept), new built-ins are added, superseded ones fold into their replacement, and the
         * person's own lists stay as they are.
         */
        fun migrate(saved: List<FilterListConfig>): List<FilterListConfig> {
            val byId = saved.associateBy { it.id }
            val out = DEFAULTS.map { d ->
                val mine = byId[d.id]
                val folded = SUPERSEDED.filterValues { it == d.id }.keys.mapNotNull { byId[it] }
                val on = when {
                    mine != null -> mine.enabled
                    folded.isNotEmpty() -> folded.any { it.enabled }
                    else -> d.enabled
                }
                d.copy(enabled = on)
            }
            val custom = saved.filter { !it.builtIn && out.none { o -> o.id == it.id } }
            return out + custom
        }
    }
}

/** How pages reach the internet. */
@Serializable
enum class ProxyMode(val label: String) { Off("Off"), Http("HTTP"), Socks("SOCKS5") }

/** Where a list sits in the Filter lists screen. */
@Serializable
enum class FilterGroup(val label: String) {
    Default("Default lists"),
    YouTube("YouTube"),
    Annoyances("Annoyances"),
    Regional("More lists"),
    Custom("Your lists"),
}

@Serializable
enum class HlsQuality(val label: String) { Best("Best quality"), Ask("Ask every time"), Smallest("Smallest file") }

@Serializable
enum class SearchEngine(val label: String, val queryUrl: String, val suggestUrl: String?) {
    Google("Google", "https://www.google.com/search?q=%s", "https://suggestqueries.google.com/complete/search?client=firefox&q=%s"),
    DuckDuckGo("DuckDuckGo", "https://duckduckgo.com/?q=%s", "https://duckduckgo.com/ac/?type=list&q=%s"),
    Bing("Bing", "https://www.bing.com/search?q=%s", null),
    Brave("Brave", "https://search.brave.com/search?q=%s", null),
    Yahoo("Yahoo", "https://search.yahoo.com/search?p=%s", null),
    Startpage("Startpage", "https://www.startpage.com/do/search?q=%s", null),
    Ecosia("Ecosia", "https://www.ecosia.org/search?q=%s", null),
    Perplexity("Perplexity", "https://www.perplexity.ai/search?q=%s", null),
    Custom("Custom", "https://www.google.com/search?q=%s", null),
}

@Serializable
enum class BackAction(val label: String) {
    CloseTabThenBrowser("Close the tab, then leave the browser"),
    LeaveBrowser("Leave the browser"),
    DoNothing("Stay on the page"),
}

@Serializable
/**
 * How pages that open new windows or jump to other sites are treated (like 1DM+'s pop-up handling).
 * "Jumps" are overlays and script links: the whole page moving to another site without the link the person tapped.
 */
enum class PopupPolicy(val label: String, val askPopups: Boolean = false, val blockPopups: Boolean = false, val askJumps: Boolean = false, val blockJumps: Boolean = false) {
    Allow("Default (allow, known ad pop-ups blocked)"),
    Ask("Always ask (pop-ups only)", askPopups = true),
    AskAll("Always ask (pop-ups, overlays, script links)", askPopups = true, askJumps = true),
    Block("Block (pop-ups only)", blockPopups = true),
    BlockAskJumps("Block pop-ups + ask overlays / script links", blockPopups = true, askJumps = true),
    BlockAll("Block all (pop-ups, overlays, script links)", blockPopups = true, blockJumps = true),
}

@Serializable
enum class DarkPages(val label: String) { FollowApp("Follow app theme"), Always("Always dark"), Never("Never") }

@Serializable
enum class SitePermission(val label: String) { Allow("Allow"), Ask("Ask"), Block("Block") }

@Serializable
enum class UserAgentMode(val label: String) { Default("Default (mobile)"), Desktop("Desktop"), Custom("Custom") }
