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
import kotlinx.coroutines.launch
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
    @ApplicationContext internal val app: Context,
    private val settingsStore: BrowserSettingsStore,
    internal val adBlock: AdBlockRepository,
) {
    internal val main = Handler(Looper.getMainLooper())
    /** 🦅 Hawk: records what streaming players play. */
    val hawk = Hawk(
        app,
        onSaved = { tabId, file, title, pageUrl -> main.post { listener?.onHawkSaved(tabId, file, title, pageUrl) } },
        onDirect = { tabId, url, title, pageUrl -> main.post { listener?.onHawkDirect(tabId, url, title, pageUrl) } },
    )
    /** The last link the person tapped in each tab, and whether it was a page-covering overlay. */
    private val lastTaps = ConcurrentHashMap<String, Triple<String, Boolean, Long>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    internal val views = LinkedHashMap<String, WebView>()
    private val wrappers = HashMap<String, MutableContextWrapper>()
    internal val tabsById = HashMap<String, BrowserTab>()
    internal val scripts = HashMap<String, MutableList<ScriptHandler>>()

    // Shields: each site's document-start code per WebView, built page code per site, and the session's farbling seed.
    internal val shieldScripts = HashMap<String, LinkedHashMap<String, ShieldHandle>>()
    internal val shieldLate = ConcurrentHashMap<String, String>()
    internal val shieldCache = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 48
    }
    internal val sessionSeed: Int = java.security.SecureRandom().nextInt()
    /** The site each tab's page is on (set when a page starts), and every host seen per site, for "Forget me". */
    internal val siteOfTab = ConcurrentHashMap<String, String>()
    /** HTTPS upgrade: tab → (host, the http address it was opened as) while the upgraded page loads; hosts with no https. */
    internal val httpsUpgrades = ConcurrentHashMap<String, Pair<String, String>>()
    internal val httpFailed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Sites the person chose to open in a normal tab despite Request-OTR (this session). */
    internal val otrAllowed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile internal var appliedProxy: String? = null
    internal val seenHosts = ConcurrentHashMap<String, MutableSet<String>>()

    /** Read from the network thread, so kept as thread-safe snapshots. */
    internal val pageHosts = ConcurrentHashMap<String, String>()
    private val maskOff: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val popups = ConcurrentHashMap<String, String>()
    internal val lastTouch = ConcurrentHashMap<String, Pair<Float, Float>>()
    @Volatile internal var settings: BrowserSettings = settingsStore.settings.value
    @Volatile private var customExtensions: CustomExtensions = CustomExtensions.parse(settings.customCaptureExtensions)
    @Volatile var darkTheme: Boolean = true

    private var activity: Activity? = null
    var listener: EngineListener? = null
    /** Site scripts and recorder: set by the script host / view model. */
    @Volatile var siteScripts: ScriptCallbacks? = null
    /** Whether each tab is loading, for automations that wait for pages (works without a listener). */
    private val loadingNow = ConcurrentHashMap<String, Boolean>()
    internal val pageUrls = ConcurrentHashMap<String, String>()
    fun isLoading(tabId: String): Boolean = loadingNow[tabId] == true
    fun urlOf(tabId: String): String? = views[tabId]?.url ?: pageUrls[tabId]

    /** The tab whose media the notification and picture-in-picture buttons control. */
    @Volatile var mediaTab: String? = null

    /** Private tabs use their own WebView profile (cookies, storage, cache) when the WebView supports it. */
    private val profilesSupported: Boolean by lazy { runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false) }
    internal val appliedSite = ConcurrentHashMap<String, String>()
    /** User agent chosen in the developer tools for one tab (until it is closed). */
    internal val uaOverride = ConcurrentHashMap<String, String>()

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
            if (shieldsKey(old) != shieldsKey(s)) invalidateShields()
            applyProxy(s)
            if (old != s) views.forEach { (id, view) -> tabsById[id]?.let { configure(view, it, s) } }
        }.launchIn(scope)
    }

    private fun shieldsKey(s: BrowserSettings) = listOf(s.siteRules, s.adBlockWhitelist, s.blockAds, s.cosmeticFiltering, s.fingerprintProtection,
        s.fingerprintAllowed, s.enableCookies, s.blockThirdPartyCookies, s.adBlockLevel, s.deAmp).hashCode()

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
    fun thumbnail(tabId: String, scale: Float = 0.25f): Bitmap? {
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

    private val _viewEpoch = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Goes up whenever a tab's WebView is replaced (a crashed page made again), so the screen attaches the new one. */
    val viewEpoch: kotlinx.coroutines.flow.StateFlow<Int> = _viewEpoch

    /** The tab's WebView, created (and its URL loaded) on first use, or woken from sleep with its history. */
    fun obtain(tab: BrowserTab): WebView {
        tabsById[tab.id] = tab
        views[tab.id]?.let { v ->
            // Most recently used last: the tabs at the front are the first to sleep.
            views.remove(tab.id); views[tab.id] = v
            return v
        }
        val wrapper = MutableContextWrapper(activity ?: app)
        val view = createWebView(wrapper, tab)
        wrappers[tab.id] = wrapper
        views[tab.id] = view
        _viewEpoch.value++
        val state = asleep.remove(tab.id)
        val restored = state != null && runCatching {
            val url = pageUrls[tab.id]?.toString()?.takeIf { it.startsWith("http") } ?: tab.url
            tabsById[tab.id]?.let { applySite(view, it, UrlResolver.hostOf(url)) }
            pageHosts[tab.id] = UrlResolver.hostOf(url).orEmpty()
            view.restoreState(state) != null
        }.getOrDefault(false)
        if (!restored && !UrlResolver.isInternal(tab.url)) load(tab.id, tab.url)
        trim(keep = tab.id)
        publishMemory()
        return view
    }

    // region Memory: every open page is a whole web renderer (tens of MB). Only the tabs used last stay alive; the
    // rest sleep with their back/forward history saved and wake on their next use, like a desktop browser.

    /** Tabs put to sleep: their saved navigation state. */
    private val asleep = HashMap<String, android.os.Bundle>()
    /** Tabs that must not sleep (the floating window's, one Hawk records). Set by the view model. */
    @Volatile var keepAwake: (String) -> Boolean = { false }

    /** How many pages may stay alive: by the phone's memory. */
    private val liveLimit: Int by lazy {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val gb = mi.totalMem / (1L shl 30)
        when { am.isLowRamDevice -> 2; gb >= 7 -> 8; gb >= 5 -> 6; gb >= 3 -> 4; else -> 3 }
    }

    data class MemoryUse(val live: Int, val sleeping: Int, val limit: Int)
    private val _memory = kotlinx.coroutines.flow.MutableStateFlow(MemoryUse(0, 0, 0))
    val memory: kotlinx.coroutines.flow.StateFlow<MemoryUse> = _memory
    private val _liveIds = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    /** Tabs whose page is in memory now; any other tab loads its page again when opened. */
    val liveIds: kotlinx.coroutines.flow.StateFlow<Set<String>> = _liveIds
    private fun publishMemory() { _memory.value = MemoryUse(views.size, asleep.size, liveLimit); _liveIds.value = views.keys.toSet() }

    /** Puts the least recently used tabs to sleep until at most [limit] pages are alive. */
    fun trim(keep: String? = null, limit: Int = liveLimit) {
        if (views.size <= limit) return
        for (id in views.keys.toList()) {
            if (views.size <= limit) break
            if (id != keep) hibernate(id)
        }
        publishMemory()
    }

    /** Frees every page not on screen now ("Free up memory"). Returns how many went to sleep. */
    fun sleepAll(): Int { val before = views.size; trim(limit = 1); trim(limit = 0); publishMemory(); return before - views.size }

    fun isAsleep(tabId: String) = tabId in asleep

    private fun hibernate(tabId: String): Boolean {
        val view = views[tabId] ?: return false
        val tab = tabsById[tabId] ?: return false
        // Never: the page on screen, private tabs (their cookies go when the last one closes), playing media,
        // the floating window's tab, a tab being recorded.
        if (tab.incognito || view.isAttachedToWindow || tabId == mediaTab || keepAwake(tabId)) return false
        val state = android.os.Bundle()
        if (runCatching { view.saveState(state) }.getOrNull() == null) return false
        asleep[tabId] = state
        views.remove(tabId)
        wrappers.remove(tabId)
        scripts.remove(tabId)
        clearShields(tabId)
        appliedSite.remove(tabId)
        loadingNow.remove(tabId)
        runCatching { view.stopLoading(); view.webChromeClient = null; view.destroy() }
        return true
    }

    init {
        // The system is short of memory: sleep everything but the page on screen.
        app.registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) main.post { trim(limit = 1) }
            }
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}
            @Deprecated("Deprecated in Java") override fun onLowMemory() { main.post { trim(limit = 1) } }
        })
    }

    // endregion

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
        @Suppress("NAME_SHADOWING") val url = shieldRewrite(tabId, url, redirect = false) ?: url
        if (holdForOtr(tabId, url)) return
        pageHosts[tabId] = UrlResolver.hostOf(url).orEmpty()
        tabsById[tabId]?.let { applySite(view, it, UrlResolver.hostOf(url)) }
        ensureShields(tabId, UrlResolver.hostOf(url), mainFrame = true)
        val headers = buildMap {
            if (settings.doNotTrack) { put("DNT", "1"); put("Sec-GPC", "1") }
            if (settings.saveData) put("Save-Data", "on")
        }
        view.loadUrl(url, headers)
    }

    fun destroy(tabId: String) {
        asleep.remove(tabId)
        val view = views.remove(tabId) ?: run { tabsById.remove(tabId); pageUrls.remove(tabId); pageHosts.remove(tabId); publishMemory(); return }
        main.post { publishMemory() }
        val tab = tabsById.remove(tabId)
        clearShields(tabId)
        httpsUpgrades.remove(tabId)
        leftSite(tabId, siteOfTab.remove(tabId), null, tab?.incognito == true)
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
    internal fun cookieManagerFor(incognito: Boolean): CookieManager =
        if (incognito && usesPrivateProfile()) runCatching { androidx.webkit.ProfileStore.getInstance().getOrCreateProfile(PRIVATE_PROFILE).cookieManager }.getOrNull() ?: CookieManager.getInstance()
        else CookieManager.getInstance()

    internal fun usesPrivateProfile() = profilesSupported && settings.isolatePrivateTabs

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
        hawk.attach(view) { tab.id }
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
            if (tab.id !in picking) return@setOnTouchListener false
            // Element picker: the next tap chooses an element to hide; the page never sees it.
            if (event.actionMasked == android.view.MotionEvent.ACTION_UP) {
                picking -= tab.id
                @Suppress("DEPRECATION")
                val scale = view.scale.takeIf { it > 0 } ?: view.resources.displayMetrics.density
                view.evaluateJavascript(PageScripts.hitTest(event.x / scale, event.y / scale)) { raw ->
                    val hit = parseHit(raw, view.url)
                    if (hit.chain.isNotEmpty()) listener?.onElementPicked(tab.id, hit) else listener?.onScriptToast(tab.id, "Nothing to hide there")
                }
            }
            true
        }
        view.setOnLongClickListener { longPress(tab.id, view) }
        return view
    }

    internal var cachedUa: String? = null

    /** Tabs waiting for a tap that picks an element to hide. */
    private val picking: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Element picker: the next tap on [tabId]'s page chooses something to hide (instead of clicking it). */
    fun startElementPicker(tabId: String) { picking += tabId }
    fun cancelElementPicker(tabId: String) { picking -= tabId }

    // endregion

    private inner class Bridge(private val tabId: String) {
        /** The link under the person's tap ("" for none) and whether it covered most of the screen (an ad overlay). */
        @JavascriptInterface
        fun onTap(href: String?, overlay: Boolean) {
            lastTaps[tabId] = Triple(href.orEmpty(), overlay, System.currentTimeMillis())
        }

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

        /** YouTube extras (SponsorBlock segments, dislike counts): fetched by the app, answered into the page. */
        @JavascriptInterface
        fun ytData(kind: String?, videoId: String?) {
            if (kind == null || videoId == null) return
            main.post {
                val view = views[tabId] ?: return@post
                if (!MediaScripts.isYouTube(android.net.Uri.parse(view.url ?: "").host)) return@post
                val cats = settings.sponsorCategories
                scope.launch(Dispatchers.IO) { MediaScripts.answer(view, kind, videoId, cats) { main.post(it) } }
            }
        }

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
                if (request.isForMainFrame && (scheme == "http" || scheme == "https") && !request.isRedirect && isJump(tabId, url, request.hasGesture())) return true
                if (request.isForMainFrame) {
                    val host = UrlResolver.hostOf(url)
                    // Shields: bounce links, AMP copies, plain http and tracking parameters are fixed before the page opens.
                    if ((scheme == "http" || scheme == "https") && request.method.equals("GET", true)) {
                        val clean = shieldRewrite(tabId, url, request.isRedirect)
                        if (clean != null && clean != url) { view.loadUrl(clean); return true }
                        if (!request.isRedirect && holdForOtr(tabId, url)) return true
                    }
                    pageHosts[tabId] = host.orEmpty()
                    pageUrls[tabId] = url
                    ensureShields(tabId, host, mainFrame = true)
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
                // Only saved pages (and Read later's offline copies) may be opened from disk.
                return !(url.contains("/browser/saved/") || url.contains("/browser/readlater/"))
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
                // Typed addresses and server redirects skip shouldOverrideUrlLoading: register the site's Shields here
                // (the page's response is still on its way, so this lands before its document starts).
                UrlResolver.hostOf(url)?.let { h -> main.post { ensureShields(tabId, h, mainFrame = true) } }
                DevLog.addRequest(tabId, url, request.method, accept, true, false)
                // A playlist opened as the page itself (WebView plays .m3u8 directly) is the stream to offer.
                if (s.captureMedia && MediaSniffer.kindOf(url) == com.kaivoflow.core.browser.MediaKind.Stream) {
                    main.post { listener?.onMediaFound(tabId, url, null, null) }
                }
                return null
            }
            // A frame from another site gets that site's Shields code too.
            if (accept != null && accept.startsWith("text/html")) request.url.host?.let { h -> if (h != pageHosts[tabId]) main.post { ensureShields(tabId, h, mainFrame = false) } }
            if (s.blockAds && !isSignInPage(pageUrls[tabId])) {
                val page = pageHosts[tabId]
                val aggressive = SiteRules.effective(s, page).adLevel == com.kaivoflow.core.browser.AdBlockLevel.Aggressive
                when (val v = adBlock.current.check(url, page, s.adBlockWhitelist, com.kaivoflow.core.browser.ResourceType.guess(url, accept), aggressive)) {
                    com.kaivoflow.core.browser.BlockVerdict.Allow -> Unit
                    else -> {
                        DevLog.addRequest(tabId, url, request.method, accept, false, true)
                        main.post { listener?.onBlocked(tabId, url) }
                        // A stand-in (empty script, 1×1 image, silent video…) keeps pages that wait for the ad from hanging.
                        val stand = (v as? com.kaivoflow.core.browser.BlockVerdict.Redirect)?.let { adBlock.resources.redirect(it.resource) }
                        return if (stand != null) WebResourceResponse(stand.mime, "utf-8", 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(stand.bytes))
                        else WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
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
            hawk.onPageStarted(tabId)
            // A pop-up's first address does not always pass shouldOverrideUrlLoading; check it here too.
            if (popups.containsKey(tabId) && url.startsWith("http") && blockAdNavigation(tabId, url, hasGesture = false)) {
                view.stopLoading()
                return
            }
            if (url.startsWith("http")) popups.remove(tabId)
            val host = UrlResolver.hostOf(url)
            val incognito = tabsById[tabId]?.incognito == true
            if (url.startsWith("http")) {
                leftSite(tabId, siteOfTab[tabId], host, incognito)
                host?.let { h -> siteOfTab[tabId] = h; seenHosts.getOrPut(AdBlocker.baseDomain(h)) { ConcurrentHashMap.newKeySet() } += h }
                if (SiteRules.effective(settings, host).cookies == com.kaivoflow.core.browser.CookiePolicy.BlockAll) purgeCookies(incognito, url)
            }
            pageHosts[tabId] = host.orEmpty()
            pageUrls[tabId] = url
            loadingNow[tabId] = true
            tabsById[tabId]?.let { applySite(view, it, host) }
            // Register Shields only after the current URL is known, so sign-in pages and CAPTCHA child frames
            // receive the authentication compatibility exemption on their very first document.
            if (url.startsWith("http")) runLateShields(tabId, view, host)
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
            httpsSettled(tabId, url)
            // "Block all cookies": whatever the server set while the page loaded goes too.
            if (url.startsWith("http") && SiteRules.effective(s, UrlResolver.hostOf(url)).cookies == com.kaivoflow.core.browser.CookiePolicy.BlockAll) {
                purgeCookies(tabsById[tabId]?.incognito == true, url)
            }
            // Site scripts for this address (and the recorder while recording in this tab).
            siteScripts?.injectionsFor(tabId, url)?.forEach { view.evaluateJavascript(it, null) }
            listener?.onPageFinished(tabId, url, view.title)
            listener?.onUrlChanged(tabId, url, view.canGoBack(), view.canGoForward())
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            listener?.onUrlChanged(tabId, url, view.canGoBack(), view.canGoForward())
        }

        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            if (httpsFallback(tabId, view, error.url)) { handler.cancel(); return }
            if (settings.ignoreSslErrors) handler.proceed() else listener?.onSslError(tabId, handler, error) ?: handler.cancel()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            val code = error.errorCode
            if (request.isForMainFrame && code != ERROR_HOST_LOOKUP && httpsFallback(tabId, view, request.url.toString())) return
            val host = request.url.host ?: return
            if (!settings.unblockWithSecureDns || SecureDns.isBlocked(host)) return
            if (code != ERROR_TIMEOUT && code != ERROR_CONNECT && code != ERROR_HOST_LOOKUP) return
            // A page or frame timed out: if the ISP's DNS is lying about it, load it again through encrypted DNS.
            Thread {
                if (SecureDns.recheckAfterFailure(host)) main.post {
                    // The tab may have been closed or put to sleep meanwhile: its old WebView is gone.
                    if (views[tabId] !== view) return@post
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
            when (listener?.popupDecision(tabId, isUserGesture)) {
                PopupDecision.Ask, PopupDecision.Block -> {
                    val ask = listener?.popupDecision(tabId, isUserGesture) == PopupDecision.Ask
                    // Learn where the pop-up wants to go without showing it, then ask (or report the block).
                    catchPopupTarget(resultMsg) { url -> listener?.onPopupTarget(tabId, url, jump = false, ask = ask) }
                    return true
                }
                else -> Unit
            }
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

    /**
     * A page moving itself to another site: by script (no tap), or through a tap on a page-covering overlay, or on
     * something that was not the link it lands on. Asked about or blocked per the pop-up setting.
     */
    private fun isJump(tabId: String, url: String, hasGesture: Boolean): Boolean {
        val from = pageHosts[tabId]?.takeIf { it.isNotBlank() } ?: return false
        val to = UrlResolver.hostOf(url) ?: return false
        if (sameSite(from, to)) return false
        val tap = lastTaps[tabId]?.takeIf { System.currentTimeMillis() - it.third < 4_000 }
        val tappedLink = hasGesture && tap != null && !tap.second && tap.first.isNotEmpty() && UrlResolver.hostOf(tap.first)?.let { sameSite(it, to) } == true
        val decision = listener?.jumpDecision(tabId, url, hasGesture, tappedLink) ?: PopupDecision.Open
        if (decision == PopupDecision.Open) return false
        lastTaps.remove(tabId)
        main.post { listener?.onPopupTarget(tabId, url, jump = true, ask = decision == PopupDecision.Ask) }
        return true
    }

    private fun sameSite(a: String, b: String): Boolean {
        fun base(h: String): String {
            val p = h.removePrefix("www.").split('.')
            // example.co.uk / example.com.br keep three labels
            return if (p.size >= 3 && p.last().length == 2 && p[p.size - 2].length <= 3) p.takeLast(3).joinToString(".") else p.takeLast(2).joinToString(".")
        }
        return base(a) == base(b)
    }

    /** Lets a pop-up start in a hidden throwaway view just long enough to learn its address. */
    private fun catchPopupTarget(resultMsg: Message, onUrl: (String) -> Unit) {
        val probe = WebView(activity ?: app)
        var done = false
        fun finish(url: String?) {
            if (done) return
            done = true
            main.post { runCatching { probe.stopLoading(); probe.destroy() } }
            if (url != null && url.startsWith("http")) main.post { onUrl(url) }
        }
        probe.settings.javaScriptEnabled = false
        probe.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean { finish(request.url.toString()); return true }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { if (url.startsWith("http")) finish(url) }
        }
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return finish(null)
        transport.webView = probe
        resultMsg.sendToTarget()
        main.postDelayed({ finish(null) }, 5_000)
    }

    /** Registers a tab the engine has not seen yet without creating its WebView (used for popups). */
    fun register(tab: BrowserTab) { tabsById[tab.id] = tab }

    /**
     * Sign-in pages keep their risk checks: sites like X refuse a login when the scripts that check the browser are
     * blocked as "trackers". Ad blocking pauses on these pages only.
     */
    internal fun isSignInPage(url: String?): Boolean {
        if (url == null) return false
        val host = UrlResolver.hostOf(url) ?: return false
        val path = url.substringAfter(host).substringBefore('?').lowercase()
        if (listOf("accounts.", "login.", "auth.", "signin.", "id.", "sso.", "passport.").any { host.startsWith(it) }) return true
        return listOf("/login", "/signin", "/sign-in", "/sign_in", "/i/flow/", "/auth", "/oauth", "/accounts/login", "/session", "/challenge", "/checkpoint").any { path.startsWith(it) }
    }

    companion object {
        const val PRIVATE_PROFILE = "kaivo-private"
    }

    /** Tells the engine which link a tap was on, and whether that link covered most of the screen (an ad overlay). */
    internal val TAP_WATCH = """
    (function(){
      if (window.__kfTap) return; window.__kfTap = 1;
      document.addEventListener('click', function(e){
        try {
          var B = window.KaivoBridge; if (!B || !B.onTap) return;
          var a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
          var overlay = false;
          if (a) {
            var r = a.getBoundingClientRect(), vw = innerWidth || 1, vh = innerHeight || 1;
            var cs = getComputedStyle(a);
            var area = Math.max(0, Math.min(r.right, vw) - Math.max(r.left, 0)) * Math.max(0, Math.min(r.bottom, vh) - Math.max(r.top, 0));
            overlay = area > vw * vh * 0.5 || parseFloat(cs.opacity) < 0.1 || (cs.position == 'fixed' && area > vw * vh * 0.25);
          }
          B.onTap(a ? a.href : '', overlay);
        } catch (_) {}
      }, true);
    })();
    """.trimIndent()

}
