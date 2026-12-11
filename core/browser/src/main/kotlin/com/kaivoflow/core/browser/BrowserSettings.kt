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
    val blockPopups: PopupPolicy = PopupPolicy.Ask,
    val adBlockWhitelist: Set<String> = emptySet(),
    val customBlockRules: String = "",
    val filterLists: List<FilterListConfig> = FilterListConfig.DEFAULTS,
    val cosmeticFiltering: Boolean = true,
    val blockAdRedirects: Boolean = true,
    val autoUpdateFilterLists: Boolean = true,

    // Media mask (blur images and videos until tapped)
    val mediaMask: Boolean = true,
    val maskBlur: Int = 28,
    val maskExceptions: Set<String> = emptySet(),

    // Download engine
    val useBuiltInDownloader: Boolean = true,
    val maxConcurrentDownloads: Int = 3,
    val partsPerDownload: Int = 16,
    val speedLimitKbps: Int = 0,
    val retryLimit: Int = 5,
    val smartSplit: Boolean = true,
    val hlsVariant: HlsQuality = HlsQuality.Best,

    // Long-press menu & captured list
    val longPressOrder: List<String> = emptyList(),
    val longPressHidden: Set<String> = emptySet(),
    val captureSort: CaptureSort = CaptureSort.Default,

    // User scripts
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
    /** Makes the phone harder to fingerprint (canvas, audio and hardware details get noise). */
    val fingerprintProtection: Boolean = false,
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

/** A filter list subscription. Its text is downloaded and cached by the Android side. */
@Serializable
data class FilterListConfig(val id: String, val name: String, val url: String, val enabled: Boolean = true, val builtIn: Boolean = true) {
    companion object {
        val DEFAULTS = listOf(
            FilterListConfig("easylist", "EasyList (ads)", "https://easylist.to/easylist/easylist.txt"),
            FilterListConfig("easyprivacy", "EasyPrivacy (trackers)", "https://easylist.to/easylist/easyprivacy.txt"),
            FilterListConfig("pgl", "Peter Lowe's ad servers", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext"),
            FilterListConfig("ubo-filters", "uBlock filters", "https://ublockorigin.github.io/uAssets/filters/filters.min.txt"),
            FilterListConfig("ubo-badware", "Badware risks", "https://ublockorigin.github.io/uAssets/filters/badware.min.txt"),
            FilterListConfig("indian", "IndianList (regional ads)", "https://easylist-downloads.adblockplus.org/indianlist.txt", enabled = false),
            FilterListConfig("adguard-base", "AdGuard Base", "https://filters.adtidy.org/extension/ublock/filters/2_without_easylist.txt", enabled = false),
            FilterListConfig("annoyances", "Cookie & annoyance banners", "https://ublockorigin.github.io/uAssets/filters/annoyances-cookies.txt", enabled = false),
            FilterListConfig("stevenblack", "StevenBlack hosts (big)", "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts", enabled = false),
        )
    }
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
enum class PopupPolicy(val label: String) { Allow("Allow"), Ask("Ask every time"), Block("Block") }

@Serializable
enum class DarkPages(val label: String) { FollowApp("Follow app theme"), Always("Always dark"), Never("Never") }

@Serializable
enum class SitePermission(val label: String) { Allow("Allow"), Ask("Ask"), Block("Block") }

@Serializable
enum class UserAgentMode(val label: String) { Default("Default (mobile)"), Desktop("Desktop"), Custom("Custom") }
