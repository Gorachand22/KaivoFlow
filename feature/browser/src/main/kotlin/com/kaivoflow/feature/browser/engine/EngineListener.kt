package com.kaivoflow.feature.browser.engine

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient

/** A download the page started (a link with Content-Disposition, a form post result, a blob). */
data class DownloadRequest(
    val url: String,
    val userAgent: String?,
    val contentDisposition: String?,
    val mime: String?,
    val contentLength: Long,
    val pageUrl: String?,
    val pageTitle: String?,
)

/** What was under the finger on a long press. */
data class HitInfo(
    val linkUrl: String?,
    val imageUrl: String?,
    val linkText: String?,
    val pageUrl: String?,
    val videoUrl: String? = null,
    val hasVideo: Boolean = false,
    val masked: Boolean = false,
    /** The element and its parents, innermost first, for "Hide element". */
    val chain: List<HitElement> = emptyList(),
)

data class HitElement(val selector: String, val tag: String, val width: Int, val height: Int)

/**
 * Everything a WebView reports, delivered on the main thread. The engine knows nothing about UI; the
 * ViewModel implements this and turns it into state.
 */
interface EngineListener {
    fun onPageStarted(tabId: String, url: String) {}
    fun onPageFinished(tabId: String, url: String, title: String?) {}
    fun onProgress(tabId: String, progress: Int) {}
    fun onTitle(tabId: String, title: String) {}
    fun onFavicon(tabId: String, icon: Bitmap) {}
    fun onUrlChanged(tabId: String, url: String, canGoBack: Boolean, canGoForward: Boolean) {}
    fun onMediaFound(tabId: String, url: String, mime: String?, pageTitle: String?) {}
    fun onBlocked(tabId: String, url: String) {}
    fun onDownloadRequested(tabId: String, request: DownloadRequest) {}
    /** Returns the id of the tab created for the new window, or null to refuse it. */
    fun onNewWindow(tabId: String, userGesture: Boolean): String? = null
    /** How a page's attempt to open a window, or to jump the whole page to another site, is treated. */
    fun popupDecision(tabId: String, userGesture: Boolean): PopupDecision = PopupDecision.Open
    fun jumpDecision(tabId: String, url: String, userGesture: Boolean, tappedLink: Boolean): PopupDecision = PopupDecision.Open
    /** A pop-up's or jump's target, once known: ask the person ([ask]) or say it was blocked. */
    fun onPopupTarget(tabId: String, url: String, jump: Boolean, ask: Boolean) {}
    /** 🦅 Hawk finished a recording of this tab. */
    fun onHawkSaved(tabId: String, file: java.io.File, title: String, pageUrl: String?) {}
    /** 🦅 Hawk found a plain video file (not a stream it must record): hand it to the downloader. */
    fun onHawkDirect(tabId: String, url: String, title: String, pageUrl: String?) {}
    fun onCloseWindow(tabId: String) {}
    fun onLongPress(tabId: String, hit: HitInfo) {}
    /** The element picker's tap landed on [hit]. */
    fun onElementPicked(tabId: String, hit: HitInfo) {}
    fun onShowFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {}
    fun onHideFullscreen() {}
    fun onPermissionRequest(tabId: String, request: PermissionRequest) { request.deny() }
    fun onGeolocationRequest(tabId: String, origin: String, callback: GeolocationPermissions.Callback) { callback.invoke(origin, false, false) }
    fun onFileChooser(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean = false
    fun onExternalLink(tabId: String, url: String) {}
    fun onSslError(tabId: String, handler: SslErrorHandler, error: SslError) { handler.cancel() }
    fun onFindResult(activeIndex: Int, total: Int, done: Boolean) {}
    /** A sign-in form was submitted on the tab's page (the host is the tab's, never what the page claims). */
    fun onLoginSubmitted(tabId: String, host: String, username: String, password: String) {}
    /** The tab's page shows a password field: offer saved logins. */
    fun onLoginForm(tabId: String, host: String) {}
    /** Media started or stopped on the page (reported only while background play is on). */
    fun onPlayback(tabId: String, playing: Boolean, title: String) {}
    fun onScriptToast(tabId: String, text: String) {}
    fun onRecordedStep(tabId: String, json: String) {}
    fun onBlob(dataUrl: String, mime: String, fileName: String) {}
    fun onRendererGone(tabId: String) {}
    /** A pop-up or a scripted redirect to an ad server was stopped. */
    /** A normal tab is about to open a sensitive site (Brave's Request-OTR list): ask about a private tab. */
    fun onRequestOtr(tabId: String, url: String) {}
    fun onAdNavigationBlocked(tabId: String, url: String, popup: Boolean) {}
}


/** Site scripts and automation, answered by the script host (kept apart from the engine). */
interface ScriptCallbacks {
    /** Ready-to-run scripts (and the recorder, while recording) for a page that just finished loading. */
    fun injectionsFor(tabId: String, url: String): List<String>
    fun onPortMessage(tabId: String, scriptId: String, portId: String, name: String, json: String)
    fun onStorage(scriptId: String, json: String)
    fun onBlob(tabId: String, scriptId: String, portId: String, fileName: String, folder: String, dataUrl: String, rid: String)
    /** chrome.runtime.getURL: a data: URL for small files (works under strict site policies), else an asset address. */
    fun assetUrl(scriptId: String, path: String): String
    fun asset(url: String): android.webkit.WebResourceResponse?

    companion object { const val ASSET_HOST = "kaivo-ext.local" }
}

/** What happens to a new window or a jump to another site. */
enum class PopupDecision { Open, Ask, Block }
