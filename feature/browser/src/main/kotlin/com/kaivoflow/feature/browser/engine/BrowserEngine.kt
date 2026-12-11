package com.kaivoflow.feature.browser.engine

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.kaivoflow.core.browser.AdBlocker
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.MediaMask
import com.kaivoflow.core.browser.BrowserTab
import com.kaivoflow.core.browser.CustomExtensions
import com.kaivoflow.core.browser.DarkPages
import com.kaivoflow.core.browser.MediaSniffer
import com.kaivoflow.core.browser.SiteRules
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.browser.UserAgents
import com.kaivoflow.feature.browser.data.AdBlockRepository
import com.kaivoflow.feature.browser.data.BrowserSettingsStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the WebViews, one per tab, for the life of the process.
 *
 * WebViews are created on a [MutableContextWrapper], so leaving the browser (to Settings, say) and coming back
 * keeps every page as it was, logins and scroll included, without leaking the Activity: [detach] swaps the
 * context back to the application. All callbacks go to one [EngineListener] on the main thread.
 *
 * Nothing in here touches KaivoFlow's engine or data; a crash in a page's renderer is contained (see
 * onRenderProcessGone) and never takes the app down.
 */
@Singleton
class BrowserEngine @Inject constructor(
    @ApplicationContext private val app: Context,
    private val settingsStore: BrowserSettingsStore,
    private val adBlock: AdBlockRepository,
) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val views = LinkedHashMap<String, WebView>()
    private val wrappers = HashMap<String, MutableContextWrapper>()
    private val tabsById = HashMap<String, BrowserTab>()
    private val scripts = HashMap<String, MutableList<ScriptHandler>>()

    /** Read from the network thread, so kept as thread-safe snapshots. */
    private val pageHosts = ConcurrentHashMap<String, String>()
    private val maskOff: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val popups = ConcurrentHashMap<String, String>()
    private val lastTouch = ConcurrentHashMap<String, Pair<Float, Float>>()
    @Volatile private var settings: BrowserSettings = settingsStore.settings.value
    @Volatile private var customExtensions: CustomExtensions = CustomExtensions.parse(settings.customCaptureExtensions)
    @Volatile var darkTheme: Boolean = true

    private var activity: Activity? = null
    var listener: EngineListener? = null
    /** Site scripts and recorder: set by the script host / view model. */
    @Volatile var siteScripts: ScriptCallbacks? = null
    /** Whether each tab is loading, for automations that wait for pages (works without a listener). */
    private val loadingNow = ConcurrentHashMap<String, Boolean>()
    private val pageUrls = ConcurrentHashMap<String, String>()
    fun isLoading(tabId: String): Boolean = loadingNow[tabId] == true
    fun urlOf(tabId: String): String? = views[tabId]?.url ?: pageUrls[tabId]

    /** The tab whose media the notification and picture-in-picture buttons control. */
    @Volatile var mediaTab: String? = null

    /** Private tabs use their own WebView profile (cookies, storage, cache) when the WebView supports it. */
    private val profilesSupported: Boolean by lazy { runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false) }
    private val appliedSite = ConcurrentHashMap<String, String>()
    /** User agent chosen in the developer tools for one tab (until it is closed). */
    private val uaOverride = ConcurrentHashMap<String, String>()

    fun setUserAgent(tabId: String, ua: String?) {
        if (ua == null) uaOverride.remove(tabId) else uaOverride[tabId] = ua
        refreshSite(tabId, reload = true)
    }

    fun userAgentOf(tabId: String): String? = views[tabId]?.settings?.userAgentString

    /** The page's TLS certificate, for the developer tools' page info. */
    fun certificate(tabId: String): android.net.http.SslCertificate? = views[tabId]?.certificate

    init {
        // A private profile left over from a killed session is wiped before any WebView uses it.
        main.post { if (profilesSupported && views.isEmpty()) runCatching { androidx.webkit.ProfileStore.getInstance().deleteProfile(PRIVATE_PROFILE) } }
        // Media buttons (notification, headset, picture-in-picture) control the tab that plays.
        com.kaivoflow.feature.browser.media.BrowserMediaBridge.handler = { cmd -> main.post { mediaTab?.let { evaluate(it, PrivacyScripts.media(cmd)) } } }
        settingsStore.settings.onEach { s ->
            val old = settings
            settings = s
            customExtensions = CustomExtensions.parse(s.customCaptureExtensions)
            if (old != s) views.forEach { (id, view) -> tabsById[id]?.let { configure(view, it, s) } }
        }.launchIn(scope)
    }

    fun attach(activity: Activity) {
        this.activity = activity
        wrappers.values.forEach { it.baseContext = activity }
    }

    fun detach() {
        activity = null
        wrappers.values.forEach { it.baseContext = app }
        views.values.forEach { (it.parent as? ViewGroup)?.removeView(it) }
    }

    fun peek(tabId: String): WebView? = views[tabId]

    /**
     * A small picture of what the tab shows right now, for the tab switcher (null when its page is not laid out,
     * e.g. a tab never shown since the app started).
     */
    fun thumbnail(tabId: String, scale: Float = 0.33f): Bitmap? {
        val v = views[tabId] ?: return null
        if (v.width <= 0 || v.height <= 0 || !v.isAttachedToWindow) return null
        return runCatching {
            val w = (v.width * scale).toInt().coerceAtLeast(1)
            val h = (v.height * scale).toInt().coerceAtLeast(1)
            Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).also { bmp ->
                val c = android.graphics.Canvas(bmp)
                c.drawColor(android.graphics.Color.WHITE)
                c.scale(scale, scale)
                c.translate(-v.scrollX.toFloat(), -v.scrollY.toFloat())
                v.draw(c)
            }
        }.getOrNull()
    }

    /** Moves a tab's WebView to another host context (the floating window), or back to the app with null. */
    fun rehome(tabId: String, context: Context?) { wrappers[tabId]?.baseContext = context ?: activity ?: app }

    /** The tab's WebView, created (and its URL loaded) on first use. */
    fun obtain(tab: BrowserTab): WebView {
        tabsById[tab.id] = tab
        views[tab.id]?.let { return it }
        val wrapper = MutableContextWrapper(activity ?: app)
        val view = createWebView(wrapper, tab)
        wrappers[tab.id] = wrapper
        views[tab.id] = view
        if (!UrlResolver.isInternal(tab.url)) load(tab.id, tab.url)
        return view
    }

    /** Updates what the engine knows about a tab (desktop mode, incognito) and re-applies settings when needed. */
    fun updateTab(tab: BrowserTab) {
        val old = tabsById[tab.id]
        tabsById[tab.id] = tab
        val view = views[tab.id] ?: return
        if (old?.desktopMode != tab.desktopMode) {
            configure(view, tab, settings)
            view.reload()
        }
    }

    fun load(tabId: String, url: String) {
        val view = views[tabId] ?: return
        pageHosts[tabId] = UrlResolver.hostOf(url).orEmpty()
        tabsById[tabId]?.let { applySite(view, it, UrlResolver.hostOf(url)) }
        val headers = buildMap {
            if (settings.doNotTrack) { put("DNT", "1"); put("Sec-GPC", "1") }
            if (settings.saveData) put("Save-Data", "on")
        }
        view.loadUrl(url, headers)
    }

    fun destroy(tabId: String) {
        val view = views.remove(tabId) ?: return
        val tab = tabsById.remove(tabId)
        appliedSite.remove(tabId)
        uaOverride.remove(tabId)
        loadingNow.remove(tabId)
        pageUrls.remove(tabId)
        DevLog.clear(tabId)
        wrappers.remove(tabId)
        scripts.remove(tabId)
        pageHosts.remove(tabId)
        maskOff.remove(tabId)
        popups.remove(tabId)
        lastTouch.remove(tabId)
        (view.parent as? ViewGroup)?.removeView(view)
        runCatching {
            view.stopLoading()
            if (tab?.incognito == true) { view.clearCache(true); view.clearFormData(); view.clearHistory() }
            view.webChromeClient = null
            view.destroy()
        }
        // The last private tab closed: forget its cookies and storage for good.
        if (tab?.incognito == true && views.keys.none { tabsById[it]?.incognito == true }) wipePrivateProfile()
    }

    private fun wipePrivateProfile() {
        if (!usesPrivateProfile()) return
        // Deleting fails while a WebView of the profile is still being torn down; try again shortly.
        fun attempt(left: Int) {
            if (views.keys.any { tabsById[it]?.incognito == true }) return
            val ok = runCatching { androidx.webkit.ProfileStore.getInstance().deleteProfile(PRIVATE_PROFILE) }.isSuccess
            if (!ok && left > 0) main.postDelayed({ attempt(left - 1) }, 1_000)
        }
        main.postDelayed({ attempt(5) }, 300)
    }

    /** The cookie store a tab uses: the private profile's for isolated private tabs. */
    private fun cookieManagerFor(incognito: Boolean): CookieManager =
        if (incognito && usesPrivateProfile()) runCatching { androidx.webkit.ProfileStore.getInstance().getOrCreateProfile(PRIVATE_PROFILE).cookieManager }.getOrNull() ?: CookieManager.getInstance()
        else CookieManager.getInstance()

    private fun usesPrivateProfile() = profilesSupported && settings.isolatePrivateTabs

    /** True when private tabs really have their own cookie jar on this phone. */
    val privateTabsIsolated: Boolean get() = usesPrivateProfile()

    /** Clears what the Privacy settings say should not outlive a session. */
    fun clearOnExit() {
        val s = settings
        if (s.clearCacheOnExit) views.values.firstOrNull()?.clearCache(true) ?: WebView(app).apply { clearCache(true); destroy() }
        if (s.clearCookiesOnExit) CookieManager.getInstance().removeAllCookies(null)
    }

    fun clearCache() { views.values.firstOrNull()?.clearCache(true) ?: runCatching { WebView(app).apply { clearCache(true); destroy() } } }
    fun clearCookies() { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() }
    fun clearWebStorage() { android.webkit.WebStorage.getInstance().deleteAllData() }

    fun cookieFor(url: String, incognito: Boolean = false): String? = cookieManagerFor(incognito).getCookie(url)

    /** Removes every cookie [host] can see by expiring each one on the host and its parent domains. */
    fun clearSiteCookies(host: String, incognito: Boolean = false): Int {
        val cm = cookieManagerFor(incognito)
        val url = "https://$host/"
        val names = cm.getCookie(url).orEmpty().split(';').mapNotNull { it.substringBefore('=').trim().takeIf(String::isNotEmpty) }.distinct()
        val domains = generateSequence(host) { h -> h.substringAfter('.', "").takeIf { it.contains('.') } }.toList()
        names.forEach { name ->
            cm.setCookie(url, "$name=; Max-Age=0; Path=/")
            domains.forEach { d -> cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=$d") }
        }
        cm.flush()
        return names.size
    }

    /** Sets one cookie ("name=value; Path=/…") for [url], from the developer tools. */
    fun setCookie(url: String, header: String, incognito: Boolean = false) {
        val cm = cookieManagerFor(incognito)
        cm.setCookie(url, header)
        cm.flush()
    }

    /** Deletes one cookie by expiring it on the host and its parent domains. */
    fun deleteCookie(host: String, name: String, incognito: Boolean = false) {
        val cm = cookieManagerFor(incognito)
        val url = "https://$host/"
        cm.setCookie(url, "$name=; Max-Age=0; Path=/")
        generateSequence(host) { h -> h.substringAfter('.', "").takeIf { it.contains('.') } }.forEach { d -> cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=$d") }
        cm.flush()
    }

    /** Stores cookies from a file (Netscape or JSON) in the normal cookie jar. Returns how many were set. */
    fun importCookies(entries: List<com.kaivoflow.core.browser.CookieEntry>): Int {
        val cm = CookieManager.getInstance()
        val now = System.currentTimeMillis() / 1000
        var n = 0
        entries.forEach { c -> com.kaivoflow.core.browser.CookieFile.toSetCookie(c, now)?.let { cm.setCookie(com.kaivoflow.core.browser.CookieFile.urlFor(c), it); n++ } }
        cm.flush()
        return n
    }

    /** Fills a saved login into the tab's page, only while the page is still on that login's site. */
    fun fillLogin(tabId: String, login: com.kaivoflow.core.browser.SavedLogin, submit: Boolean = false, done: (String?) -> Unit = {}) {
        val view = views[tabId] ?: return
        val host = UrlResolver.hostOf(view.url) ?: return
        if (AdBlocker.baseDomain(host) != AdBlocker.baseDomain(login.host)) return
        view.evaluateJavascript(PrivacyScripts.fill(login.username, login.password, submit)) { done(it) }
    }

    fun pauseAllMedia() = views.values.forEach { it.evaluateJavascript(PrivacyScripts.PAUSE_ALL, null) }

    /** A screenshot of what the tab shows, or null when it has no size yet. */
    fun capture(tabId: String): Bitmap? {
        val view = views[tabId] ?: return null
        if (view.width <= 0 || view.height <= 0) return null
        return runCatching { Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) } }.getOrNull()
    }

    /** Fetches a blob: URL inside the page and hands it back through [EngineListener.onBlob]. */
    fun fetchBlob(tabId: String, url: String, fileName: String) {
        views[tabId]?.evaluateJavascript(SnifferScript.blobFetch(url, fileName), null)
    }

    // region WebView construction

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun createWebView(context: Context, tab: BrowserTab): WebView {
        val view = WebView(context)
        // Must happen before the WebView does anything else.
        if (tab.incognito && usesPrivateProfile()) {
            runCatching { androidx.webkit.ProfileStore.getInstance().getOrCreateProfile(PRIVATE_PROFILE); WebViewCompat.setProfile(view, PRIVATE_PROFILE) }
        }
        view.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        configure(view, tab, settings)
        view.addJavascriptInterface(Bridge(tab.id), SnifferScript.BRIDGE)
        view.webViewClient = Client(tab.id)
        view.webChromeClient = Chrome(tab.id)
        view.setDownloadListener { url, ua, cd, mime, length ->
            val title = view.title
            val page = view.url
            listener?.onDownloadRequested(tab.id, DownloadRequest(url, ua, cd, mime, length, page, title))
        }
        view.setFindListener { active, total, done -> listener?.onFindResult(active, total, done) }
        // Remember where the finger went down, so a long press can ask the page what is under it.
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) lastTouch[tab.id] = event.x to event.y
            false
        }
        view.setOnLongClickListener { longPress(tab.id, view) }
        return view
    }

    private fun configure(view: WebView, tab: BrowserTab, s: BrowserSettings) {
        val ws = view.settings
        ws.javaScriptEnabled = s.javaScript
        ws.domStorageEnabled = true
        @Suppress("DEPRECATION")
        ws.databaseEnabled = true
        ws.loadsImagesAutomatically = !s.blockImages
        ws.blockNetworkImage = s.blockImages
        ws.setSupportMultipleWindows(true)
        ws.javaScriptCanOpenWindowsAutomatically = s.blockPopups != com.kaivoflow.core.browser.PopupPolicy.Block
        ws.useWideViewPort = s.wideViewport
        ws.loadWithOverviewMode = s.overviewMode
        ws.setSupportZoom(true)
        ws.builtInZoomControls = true
        ws.displayZoomControls = false
        ws.textZoom = s.textZoom
        ws.mediaPlaybackRequiresUserGesture = !s.autoplayMedia
        // Needed for saved pages (file://.../browser/saved/); other file URLs are refused in shouldOverrideUrlLoading.
        ws.allowFileAccess = true
        ws.allowContentAccess = true
        ws.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        ws.defaultTextEncodingName = s.textEncoding
        ws.cacheMode = if (tab.incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
        ws.safeBrowsingEnabled = s.safeBrowsing
        ws.userAgentString = UserAgents.forTab(s, tab.desktopMode, defaultUserAgent())

        val cookies = cookieManagerFor(tab.incognito)
        val accept = if (tab.incognito) s.enableCookies && (s.incognitoCookies || usesPrivateProfile()) else s.enableCookies
        cookies.setAcceptCookie(accept)
        cookies.setAcceptThirdPartyCookies(view, accept && !s.blockThirdPartyCookies)
        WebView.setWebContentsDebuggingEnabled(s.webViewDebugging)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            val dark = when (s.darkPages) { DarkPages.Always -> true; DarkPages.Never -> false; DarkPages.FollowApp -> darkTheme }
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(ws, dark)
        }
        // Sites that refuse sign-in inside apps look for the "Android WebView" brand in the client hints; send the
        // brands Chrome sends (with the WebView's own Chromium version).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) runCatching {
            val major = Regex("""Chrome/(\d+)""").find(defaultUserAgent())?.groupValues?.get(1) ?: "126"
            val full = Regex("""Chrome/([\d.]+)""").find(defaultUserAgent())?.groupValues?.get(1) ?: "$major.0.0.0"
            fun brand(name: String, v: String) = androidx.webkit.UserAgentMetadata.BrandVersion.Builder().setBrand(name).setMajorVersion(v).setFullVersion(if (v == major) full else "$v.0.0.0").build()
            val current = WebSettingsCompat.getUserAgentMetadata(ws)
            WebSettingsCompat.setUserAgentMetadata(ws, androidx.webkit.UserAgentMetadata.Builder(current)
                .setBrandVersionList(listOf(brand("Chromium", major), brand("Google Chrome", major), brand("Not/A)Brand", "99")))
                .setFullVersion(full)
                .build())
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(ws, if (s.removeIdentifyingHeaders) emptySet() else setOf("*"))
        }
        installScripts(view, tab.id, s)
        appliedSite.remove(tab.id)
        applySite(view, tab, pageHosts[tab.id]?.takeIf { it.isNotEmpty() } ?: UrlResolver.hostOf(view.url))
    }

    /**
     * Per-site settings (JavaScript, images, zoom, desktop mode, dark pages, autoplay) for the site the tab is on.
     * Returns true when something that only takes effect on the next load (JavaScript, user agent) changed.
     */
    private fun applySite(view: WebView, tab: BrowserTab, host: String?): Boolean {
        val s = settings
        val e = SiteRules.effective(s, host)
        val key = "${uaOverride[tab.id]}|$host|${e.javaScript}|${e.desktopMode}|${e.blockImages}|${e.textZoom}|${e.darkPages}|${e.autoplay}|${tab.desktopMode}|$darkTheme"
        if (appliedSite[tab.id] == key) return false
        appliedSite[tab.id] = key
        val ws = view.settings
        val ua = uaOverride[tab.id] ?: UserAgents.forTab(s, e.desktopMode ?: tab.desktopMode, defaultUserAgent())
        val needsReload = ws.javaScriptEnabled != e.javaScript || ws.userAgentString != ua
        ws.javaScriptEnabled = e.javaScript
        ws.userAgentString = ua
        ws.loadsImagesAutomatically = !e.blockImages
        ws.blockNetworkImage = e.blockImages
        ws.textZoom = e.textZoom
        ws.mediaPlaybackRequiresUserGesture = !e.autoplay
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(ws, when (e.darkPages) { DarkPages.Always -> true; DarkPages.Never -> false; DarkPages.FollowApp -> darkTheme })
        }
        return needsReload
    }

    /** Re-applies per-site settings to a tab after the person changed its site's rule. */
    fun refreshSite(tabId: String, reload: Boolean) {
        val view = views[tabId] ?: return
        val tab = tabsById[tabId] ?: return
        appliedSite.remove(tabId)
        val changed = applySite(view, tab, UrlResolver.hostOf(view.url))
        if (reload || changed) view.reload()
    }

    private fun installScripts(view: WebView, tabId: String, s: BrowserSettings) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        scripts.remove(tabId)?.forEach { runCatching { it.remove() } }
        val handlers = mutableListOf<ScriptHandler>()
        val all = setOf("*")
        handlers += WebViewCompat.addDocumentStartJavaScript(view, PageScripts.BOOTSTRAP, all)
        if (s.captureMedia) handlers += WebViewCompat.addDocumentStartJavaScript(view, SnifferScript.SOURCE, all)
        val startScripts = s.userScripts.filter { it.enabled && it.runAtStart }
        if (startScripts.isNotEmpty()) handlers += WebViewCompat.addDocumentStartJavaScript(view, UserScriptRunner.documentStart(startScripts), all)
        if (s.preventWebRtcLeak) handlers += WebViewCompat.addDocumentStartJavaScript(view, SnifferScript.BLOCK_WEBRTC, all)
        if (s.savePasswords || s.autofillPasswords) handlers += WebViewCompat.addDocumentStartJavaScript(view, PrivacyScripts.LOGIN_WATCH, all)
        if (s.fingerprintProtection) handlers += WebViewCompat.addDocumentStartJavaScript(view, PrivacyScripts.ANTI_FINGERPRINT, all)
        if (s.backgroundPlay) handlers += WebViewCompat.addDocumentStartJavaScript(view, PrivacyScripts.KEEP_VISIBLE, all)
        scripts[tabId] = handlers
    }

    private var cachedUa: String? = null
    private fun defaultUserAgent(): String = cachedUa ?: runCatching { WebSettings.getDefaultUserAgent(app) }.getOrDefault("").also { cachedUa = it }

    private fun longPress(tabId: String, view: WebView): Boolean {
        val hit = view.hitTestResult
        val type = hit.type
        if (type == WebView.HitTestResult.EDIT_TEXT_TYPE) return false
        val extra = hit.extra
        val (x, y) = lastTouch[tabId] ?: (view.width / 2f to view.height / 2f)
        @Suppress("DEPRECATION")
        val scale = view.scale.takeIf { it > 0 } ?: view.resources.displayMetrics.density
        // Ask the page what is under the finger: links, images, videos and background images the WebView
        // hit test misses, plus a selector for "Hide element".
        view.evaluateJavascript(PageScripts.hitTest(x / scale, y / scale)) { raw ->
            val info = parseHit(raw, view.url)
            val merged = when (type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> info.copy(linkUrl = info.linkUrl ?: extra)
                WebView.HitTestResult.IMAGE_TYPE -> info.copy(imageUrl = info.imageUrl ?: extra)
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> info.copy(imageUrl = info.imageUrl ?: extra)
                else -> info
            }
            // On plain text the WebView's own selection wins; the sheet only opens for links, images and media.
            val media = merged.linkUrl != null || merged.imageUrl != null || merged.videoUrl != null || merged.hasVideo || merged.masked
            if (media || type != WebView.HitTestResult.UNKNOWN_TYPE) listener?.onLongPress(tabId, merged)
        }
        // Text keeps its normal selection behaviour; everything else is handled by our sheet.
        return type != WebView.HitTestResult.UNKNOWN_TYPE
    }

    private fun parseHit(raw: String?, pageUrl: String?): HitInfo {
        val json = runCatching {
            val unquoted = if (raw != null && raw.startsWith("\"")) org.json.JSONTokener(raw).nextValue() as String else raw
            org.json.JSONObject(unquoted ?: "{}")
        }.getOrNull() ?: return HitInfo(null, null, null, pageUrl)
        val chain = json.optJSONArray("chain")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { o -> HitElement(o.optString("sel"), o.optString("tag"), o.optInt("w"), o.optInt("h")) } }
        }.orEmpty()
        fun str(k: String) = json.optString(k).takeIf { it.isNotBlank() && it != "null" }
        return HitInfo(
            linkUrl = str("link")?.takeIf { it.startsWith("http") || it.startsWith("mailto") || it.startsWith("tel") },
            imageUrl = str("img")?.takeIf { it.startsWith("http") || it.startsWith("data:") },
            linkText = str("text"),
            pageUrl = pageUrl,
            videoUrl = str("video")?.takeIf { it.startsWith("http") || it.startsWith("blob:") },
            hasVideo = json.optBoolean("hasVideo"),
            masked = json.optBoolean("masked"),
            chain = chain,
        )
    }
    // endregion

    private inner class Bridge(private val tabId: String) {
        @JavascriptInterface
        fun onMedia(url: String?, tag: String?, title: String?) {
            if (url.isNullOrBlank() || url.length > MediaSniffer.URL_LENGTH_MAX) return
            val mime = when (tag) { "audio" -> "audio/*"; "video", "play" -> "video/*"; "track" -> "text/vtt"; else -> null }
            main.post { listener?.onMediaFound(tabId, url, mime, title) }
        }

        @JavascriptInterface
        fun onBlob(dataUrl: String?, mime: String?, name: String?) {
            if (dataUrl.isNullOrEmpty()) return
            main.post { listener?.onBlob(dataUrl, mime.orEmpty(), name.orEmpty()) }
        }

        @JavascriptInterface
        fun onBlobError(message: String?) { /* the page refused; nothing to save */ }

        /** A sign-in was submitted. The site is taken from the tab, not from the page, so a page cannot fake it. */
        @JavascriptInterface
        fun onLogin(username: String?, password: String?) {
            if (password.isNullOrEmpty() || password.length > 512) return
            val host = pageHosts[tabId]?.takeIf { it.isNotBlank() } ?: return
            main.post { listener?.onLoginSubmitted(tabId, host, username.orEmpty().take(256), password) }
        }

        // Site scripts: messages, storage, files and toasts. All handling happens in the app.
        @JavascriptInterface
        fun extPort(scriptId: String?, portId: String?, name: String?, json: String?) {
            if (scriptId.isNullOrBlank() || portId.isNullOrBlank() || json == null || json.length > 200_000) return
            siteScripts?.onPortMessage(tabId, scriptId, portId, name.orEmpty(), json)
        }

        @JavascriptInterface
        fun extStorageSet(scriptId: String?, json: String?) { if (!scriptId.isNullOrBlank() && json != null) siteScripts?.onStorage(scriptId, json) }

        @JavascriptInterface
        fun extToast(text: String?) { if (!text.isNullOrBlank()) main.post { listener?.onScriptToast(tabId, text.take(300)) } }

        @JavascriptInterface
        fun extBlob(scriptId: String?, portId: String?, fileName: String?, folder: String?, dataUrl: String?, rid: String?) {
            if (scriptId.isNullOrBlank() || portId.isNullOrBlank() || dataUrl.isNullOrBlank()) return
            siteScripts?.onBlob(tabId, scriptId, portId, fileName.orEmpty(), folder.orEmpty(), dataUrl, rid.orEmpty())
        }

        @JavascriptInterface
        fun extAsset(scriptId: String?, path: String?): String = siteScripts?.assetUrl(scriptId.orEmpty(), path.orEmpty()).orEmpty()

        /** The recorder reports one captured step (JSON). */
        @JavascriptInterface
        fun rpaStep(json: String?) { if (json != null && json.length < 20_000) main.post { listener?.onRecordedStep(tabId, json) } }

        @JavascriptInterface
        fun onPlayback(playing: Boolean, title: String?) {
            main.post { listener?.onPlayback(tabId, playing, title.orEmpty().take(200)) }
        }

        @JavascriptInterface
        fun onLoginForm() {
            val host = pageHosts[tabId]?.takeIf { it.isNotBlank() } ?: return
            main.post { listener?.onLoginForm(tabId, host) }
        }

        /** Ad-hiding CSS for the page's host, asked for synchronously at document start. */
        @JavascriptInterface
        fun cosmeticCss(host: String?): String {
            val s = settings
            if (!s.blockAds || !s.cosmeticFiltering || host.isNullOrBlank()) return ""
            if (AdBlocker.isListed(host, s.adBlockWhitelist)) return ""
            return runCatching { adBlock.current.cosmeticCss(host) }.getOrDefault("")
        }

        /** Media-mask CSS, or "" when the mask is off for this tab or site. */
        @JavascriptInterface
        fun maskCss(host: String?): String {
            val s = settings
            if (!s.mediaMask || maskOff.contains(tabId)) return ""
            if (host != null && AdBlocker.isListed(host, s.maskExceptions)) return ""
            return MediaMask.css(s.maskBlur.coerceIn(4, 60))
        }
    }

    // region Page helpers

    /** Runs [script] in the tab's page and hands back its result (a JSON string or "null"). */
    fun evaluate(tabId: String, script: String, callback: ((String?) -> Unit)? = null) {
        val view = views[tabId] ?: return callback?.invoke(null) ?: Unit
        view.evaluateJavascript(script) { result -> callback?.invoke(result) }
    }

    /** Media mask on or off for one tab, applied instantly without reloading. */
    fun setMaskForTab(tabId: String, on: Boolean) {
        if (on) maskOff.remove(tabId) else maskOff.add(tabId)
        val view = views[tabId] ?: return
        if (on && settings.mediaMask) {
            view.evaluateJavascript("if(window.__kaivoStyle){window.__kaivoStyle('kaivo-mask', ${org.json.JSONObject.quote(MediaMask.css(settings.maskBlur))});}" + PageScripts.setMask(true), null)
        } else {
            view.evaluateJavascript(PageScripts.setMask(false), null)
        }
    }

    fun isMaskOn(tabId: String): Boolean = settings.mediaMask && !maskOff.contains(tabId)

    /** Marks a tab as a pop-up opened by a page on [openerHost]; its first address is checked against the lists. */
    fun markPopup(tabId: String, openerHost: String?) { popups[tabId] = openerHost.orEmpty() }

    // endregion

    private inner class Client(private val tabId: String) : WebViewClient() {

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            val scheme = request.url.scheme?.lowercase()
            if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data" || scheme == "blob" || scheme == "javascript") {
                if (request.isForMainFrame && (scheme == "http" || scheme == "https") && blockAdNavigation(tabId, url, request.hasGesture())) return true
                if (request.isForMainFrame) {
                    val host = UrlResolver.hostOf(url)
                    pageHosts[tabId] = host.orEmpty()
                    pageUrls[tabId] = url
                    // Moving to a site with different JavaScript or desktop settings: restart the load with them.
                    val tab = tabsById[tabId]
                    if (tab != null && (scheme == "http" || scheme == "https") && !request.isRedirect && applySite(view, tab, host)) {
                        view.loadUrl(url)
                        return true
                    }
                }
                return false
            }
            if (scheme == "file") {
                // Only saved pages may be opened from disk.
                return !url.contains("/browser/saved/")
            }
            // Sites (Reddit, X, Instagram…) push people into their apps without a tap: stay in the browser. If the
            // app link carries a web fallback, open that here instead.
            if (!request.hasGesture() && scheme != "mailto" && scheme != "tel") {
                val fallback = if (scheme == "intent") runCatching { android.content.Intent.parseUri(url, android.content.Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") }.getOrNull() else null
                if (fallback != null && fallback.startsWith("http")) view.loadUrl(fallback)
                return true
            }
            listener?.onExternalLink(tabId, url)
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val s = settings
            val url = request.url.toString()
            if (request.url.host == ScriptCallbacks.ASSET_HOST) return siteScripts?.asset(request.url.toString())
            // Sites blocked by the ISP's DNS load through encrypted DNS instead (pages and frames are checked first).
            if (settings.unblockWithSecureDns && request.method.equals("GET", true)) {
                val h = request.url.host
                if (h != null) {
                    // Every host is checked once (a cheap local lookup; encrypted DNS only when the answer looks blocked).
                    if (SecureDns.isBlocked(h) || SecureDns.check(h)) {
                        val incognito = tabsById[tabId]?.incognito == true
                        val ua = request.requestHeaders?.entries?.firstOrNull { it.key.equals("User-Agent", true) }?.value
                        SecureDns.fetch(request, cookieManagerFor(incognito), ua)?.let { r ->
                            if (request.isForMainFrame) pageHosts[tabId] = UrlResolver.hostOf(request.url.toString()).orEmpty()
                            return r
                        }
                    }
                }
            }
            val accept = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Accept", true) }?.value
            if (request.isForMainFrame) {
                pageHosts[tabId] = UrlResolver.hostOf(url).orEmpty()
                pageUrls[tabId] = url
                DevLog.addRequest(tabId, url, request.method, accept, true, false)
                return null
            }
            if (s.blockAds && !isSignInPage(pageUrls[tabId])) {
                val page = pageHosts[tabId]
                if (adBlock.current.shouldBlock(url, page, s.adBlockWhitelist, com.kaivoflow.core.browser.ResourceType.guess(url, accept))) {
                    DevLog.addRequest(tabId, url, request.method, accept, false, true)
                    main.post { listener?.onBlocked(tabId) }
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
            }
            DevLog.addRequest(tabId, url, request.method, accept, false, false)
            if (s.captureMedia) {
                val mimeHint = accept?.takeIf { it.startsWith("video/") || it.startsWith("audio/") }
                if (MediaSniffer.shouldCapture(url, mimeHint, s.captureKinds, customExtensions) != null) {
                    main.post { listener?.onMediaFound(tabId, url, mimeHint, null) }
                }
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            // A pop-up's first address does not always pass shouldOverrideUrlLoading; check it here too.
            if (popups.containsKey(tabId) && url.startsWith("http") && blockAdNavigation(tabId, url, hasGesture = false)) {
                view.stopLoading()
                return
            }
            if (url.startsWith("http")) popups.remove(tabId)
            pageHosts[tabId] = UrlResolver.hostOf(url).orEmpty()
            pageUrls[tabId] = url
            loadingNow[tabId] = true
            tabsById[tabId]?.let { applySite(view, it, UrlResolver.hostOf(url)) }
            listener?.onPageStarted(tabId, url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            val s = settings
            // Older WebViews without document-start scripts get the sniffer now instead.
            if (s.captureMedia && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                view.evaluateJavascript(SnifferScript.SOURCE, null)
            }
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) view.evaluateJavascript(PageScripts.BOOTSTRAP, null)
            if (s.forceTextSelection) view.evaluateJavascript(SnifferScript.FORCE_SELECT, null)
            loadingNow[tabId] = false
            pageUrls[tabId] = url
            // Site scripts for this address (and the recorder while recording in this tab).
            siteScripts?.injectionsFor(tabId, url)?.forEach { view.evaluateJavascript(it, null) }
            s.userScripts.filter { !it.runAtStart && it.appliesTo(url) }.forEach { script ->
                view.evaluateJavascript(UserScriptRunner.wrap(script), null)
            }
            listener?.onPageFinished(tabId, url, view.title)
            listener?.onUrlChanged(tabId, url, view.canGoBack(), view.canGoForward())
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            listener?.onUrlChanged(tabId, url, view.canGoBack(), view.canGoForward())
        }

        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            if (settings.ignoreSslErrors) handler.proceed() else listener?.onSslError(tabId, handler, error) ?: handler.cancel()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            val code = error.errorCode
            val host = request.url.host ?: return
            if (!settings.unblockWithSecureDns || SecureDns.isBlocked(host)) return
            if (code != ERROR_TIMEOUT && code != ERROR_CONNECT && code != ERROR_HOST_LOOKUP) return
            // A page or frame timed out: if the ISP's DNS is lying about it, load it again through encrypted DNS.
            Thread {
                if (SecureDns.recheckAfterFailure(host)) main.post {
                    if (request.isForMainFrame) view.reload() else view.evaluateJavascript(SecureDns.reloadFramesJs(host), null)
                    listener?.onScriptToast(tabId, "$host is blocked by your network — opened through secure DNS")
                }
            }.start()
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            DevLog.markStatus(tabId, request.url.toString(), errorResponse.statusCode)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // A page crashed its renderer. Drop that WebView only; the app and other tabs carry on.
            destroy(tabId)
            listener?.onRendererGone(tabId)
            return true
        }
    }

    private inner class Chrome(private val tabId: String) : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) { listener?.onProgress(tabId, newProgress) }
        override fun onReceivedTitle(view: WebView, title: String?) { if (!title.isNullOrBlank()) listener?.onTitle(tabId, title) }
        override fun onReceivedIcon(view: WebView, icon: Bitmap?) { if (icon != null) listener?.onFavicon(tabId, icon) }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            val newId = listener?.onNewWindow(tabId, isUserGesture) ?: return false
            val tab = tabsById[newId] ?: return false
            val child = obtain(tab)
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            transport.webView = child
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) { listener?.onCloseWindow(tabId) }

        override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
            DevLog.addConsole(tabId, message.messageLevel().name.lowercase(), message.message(), "${message.sourceId().substringAfterLast('/')}:${message.lineNumber()}")
            return true
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) { listener?.onShowFullscreen(view, callback) ?: callback.onCustomViewHidden() }
        override fun onHideCustomView() { listener?.onHideFullscreen() }

        override fun onPermissionRequest(request: PermissionRequest) { listener?.onPermissionRequest(tabId, request) ?: request.deny() }
        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
            listener?.onGeolocationRequest(tabId, origin, callback) ?: callback.invoke(origin, false, false)
        }

        override fun onShowFileChooser(webView: WebView, filePathCallback: ValueCallback<Array<Uri>>, fileChooserParams: FileChooserParams): Boolean =
            listener?.onFileChooser(filePathCallback, fileChooserParams) ?: false
    }

    /**
     * Pop-ups landing on ad servers, and scripted (no-tap) redirects of the whole page to an ad server, are refused.
     * Returns true when the navigation was blocked.
     */
    private fun blockAdNavigation(tabId: String, url: String, hasGesture: Boolean): Boolean {
        val s = settings
        if (!s.blockAds) return false
        val opener = popups[tabId]
        val blocked = when {
            opener != null -> adBlock.current.shouldBlockPopup(url, opener.ifBlank { null }, s.adBlockWhitelist)
            s.blockAdRedirects && !hasGesture -> {
                val page = pageHosts[tabId]
                (page == null || !AdBlocker.isListed(page, s.adBlockWhitelist)) && adBlock.current.isAdServer(url)
            }
            else -> false
        }
        if (blocked) {
            val wasPopup = opener != null
            popups.remove(tabId)
            main.post { listener?.onAdNavigationBlocked(tabId, url, wasPopup) }
        }
        return blocked
    }

    /** Registers a tab the engine has not seen yet without creating its WebView (used for popups). */
    fun register(tab: BrowserTab) { tabsById[tab.id] = tab }

    /**
     * Sign-in pages keep their risk checks: sites like X refuse a login when the scripts that check the browser are
     * blocked as "trackers". Ad blocking pauses on these pages only.
     */
    private fun isSignInPage(url: String?): Boolean {
        if (url == null) return false
        val host = UrlResolver.hostOf(url) ?: return false
        val path = url.substringAfter(host).substringBefore('?').lowercase()
        if (listOf("accounts.", "login.", "auth.", "signin.", "id.", "sso.", "passport.").any { host.startsWith(it) }) return true
        return listOf("/login", "/signin", "/sign-in", "/sign_in", "/i/flow/", "/auth", "/oauth", "/accounts/login", "/session", "/challenge", "/checkpoint").any { path.startsWith(it) }
    }

    companion object {
        const val PRIVATE_PROFILE = "kaivo-private"
    }
}
