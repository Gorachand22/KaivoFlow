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

// Making a tab's WebView: settings, clients, scripts and bridges.
// Part of BrowserEngine, kept in its own file. Extension functions: they work on the class itself.

internal fun BrowserEngine.configure(view: WebView, tab: BrowserTab, s: BrowserSettings) {
    val ws = view.settings
    ws.javaScriptEnabled = s.javaScript
    ws.domStorageEnabled = true
    @Suppress("DEPRECATION")
    ws.databaseEnabled = true
    ws.loadsImagesAutomatically = !s.blockImages
    ws.blockNetworkImage = s.blockImages
    ws.setSupportMultipleWindows(true)
    ws.javaScriptCanOpenWindowsAutomatically = !s.blockPopups.blockPopups || s.blockPopups.askPopups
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
internal fun BrowserEngine.applySite(view: WebView, tab: BrowserTab, host: String?): Boolean {
    val s = settings
    val e = SiteRules.effective(s, host)
    val key = "${uaOverride[tab.id]}|$host|${e.javaScript}|${e.desktopMode}|${e.blockImages}|${e.textZoom}|${e.darkPages}|${e.autoplay}|${tab.desktopMode}|$darkTheme|${e.cookies}"
    if (appliedSite[tab.id] == key) return false
    appliedSite[tab.id] = key
    applyCookiePolicy(view, tab.incognito, host)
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
fun BrowserEngine.refreshSite(tabId: String, reload: Boolean) {
    val view = views[tabId] ?: return
    val tab = tabsById[tabId] ?: return
    appliedSite.remove(tabId)
    val changed = applySite(view, tab, UrlResolver.hostOf(view.url))
    if (reload || changed) view.reload()
}


internal fun BrowserEngine.installScripts(view: WebView, tabId: String, s: BrowserSettings) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    scripts.remove(tabId)?.forEach { runCatching { it.remove() } }
    val handlers = mutableListOf<ScriptHandler>()
    val all = setOf("*")
    handlers += WebViewCompat.addDocumentStartJavaScript(view, PageScripts.BOOTSTRAP, all)
    handlers += WebViewCompat.addDocumentStartJavaScript(view, TAP_WATCH, all)
    handlers += WebViewCompat.addDocumentStartJavaScript(view, Hawk.SCRIPT, all)
    if (s.captureMedia) handlers += WebViewCompat.addDocumentStartJavaScript(view, SnifferScript.SOURCE, all)
    if (s.preventWebRtcLeak) handlers += WebViewCompat.addDocumentStartJavaScript(view, SnifferScript.BLOCK_WEBRTC, all)
    if (s.savePasswords || s.autofillPasswords) handlers += WebViewCompat.addDocumentStartJavaScript(view, PrivacyScripts.LOGIN_WATCH, all)
    if (s.backgroundPlay) handlers += WebViewCompat.addDocumentStartJavaScript(view, PrivacyScripts.KEEP_VISIBLE, all)
    MediaScripts.youtube(s)?.let { code ->
        runCatching { WebViewCompat.addDocumentStartJavaScript(view, code, MediaScripts.YOUTUBE_ORIGINS) }.getOrNull()?.let { handlers += it }
    }
    scripts[tabId] = handlers
}


internal fun BrowserEngine.defaultUserAgent(): String = cachedUa ?: runCatching { WebSettings.getDefaultUserAgent(app) }.getOrDefault("").also { cachedUa = it }


internal fun BrowserEngine.longPress(tabId: String, view: WebView): Boolean {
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


internal fun BrowserEngine.parseHit(raw: String?, pageUrl: String?): HitInfo {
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
