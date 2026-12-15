package com.kaivoflow.feature.browser

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import android.net.Uri
import android.net.http.SslError
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kaivoflow.core.browser.BackAction
import com.kaivoflow.core.browser.BrowserLibrary
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.BrowserTab
import com.kaivoflow.core.browser.CaptureFilter
import com.kaivoflow.core.browser.CaptureList
import com.kaivoflow.core.browser.CapturedMedia
import com.kaivoflow.core.browser.MediaKind
import com.kaivoflow.core.browser.MediaSniffer
import com.kaivoflow.core.browser.PopupPolicy
import com.kaivoflow.core.browser.SitePermission
import com.kaivoflow.core.browser.TabsState
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.browser.UserAgents
import com.kaivoflow.feature.browser.data.AdBlockRepository
import com.kaivoflow.feature.browser.data.BrowserLibraryStore
import com.kaivoflow.feature.browser.data.BrowserSettingsStore
import com.kaivoflow.feature.browser.engine.BrowserEngine
import com.kaivoflow.feature.browser.engine.DownloadJob
import com.kaivoflow.feature.browser.engine.DownloadRequest
import com.kaivoflow.feature.browser.engine.DownloadStarter
import com.kaivoflow.feature.browser.engine.EngineListener
import com.kaivoflow.feature.browser.engine.HitInfo
import com.kaivoflow.feature.browser.engine.MediaProbe
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.UUID
import javax.inject.Inject

// Developer tools: console, network log, page source, auto refresh.
// Part of BrowserViewModel, kept in its own file. Extension functions: they work on the class itself.


/** Runs a page script for the developer tools and hands back its string result (unquoted). */
fun BrowserViewModel.devRun(script: String, callback: (String) -> Unit = {}) {
    val id = currentId ?: return callback("")
    engine.evaluate(id, script) { raw -> callback(unquote(raw)) }
}


fun BrowserViewModel.devConsole(code: String, callback: (String) -> Unit) = devRun(com.kaivoflow.feature.browser.engine.DevScripts.run(code), callback)


fun BrowserViewModel.devTabId(): String? = currentId


/** Response headers of the current page (a fresh request with the page's cookies). */
fun BrowserViewModel.devHeaders(callback: (List<Pair<String, String>>) -> Unit) {
    val url = currentPage()?.url?.takeIf { it.startsWith("http") } ?: return callback(emptyList())
    val ua = currentTab?.let { engine.userAgentOf(it.id) }
    val cookies = engine.cookieFor(url, currentTab?.incognito == true)
    viewModelScope.launch {
        val list = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 10_000; conn.readTimeout = 10_000
                    ua?.let { conn.setRequestProperty("User-Agent", it) }
                    cookies?.let { conn.setRequestProperty("Cookie", it) }
                    val code = conn.responseCode
                    listOf("Status" to "$code ${conn.responseMessage.orEmpty()}") +
                        conn.headerFields.filterKeys { it != null }.flatMap { (k, v) -> v.map { k!! to it } }.sortedBy { it.first.lowercase() }
                } finally { conn.disconnect() }
            }.getOrElse { listOf("Error" to (it.message ?: it.javaClass.simpleName)) }
        }
        callback(list)
    }
}


/** The page as a curl command, with its user agent, referer and cookies, for terminals and scripts. */
fun BrowserViewModel.curlFor(url: String): String {
    val tab = currentTab
    val ua = tab?.let { engine.userAgentOf(it.id) }
    val cookies = engine.cookieFor(url, tab?.incognito == true)
    fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
    return buildString {
        append("curl -L ").append(q(url))
        ua?.let { append(" \\\n  -H ").append(q("User-Agent: $it")) }
        currentPage()?.url?.takeIf { it != url && it.startsWith("http") }?.let { append(" \\\n  -H ").append(q("Referer: $it")) }
        cookies?.takeIf { it.isNotBlank() }?.let { append(" \\\n  -H ").append(q("Cookie: $it")) }
    }
}


fun BrowserViewModel.cookieList(): List<Pair<String, String>> {
    val url = currentPage()?.url?.takeIf { it.startsWith("http") } ?: return emptyList()
    return engine.cookieFor(url, currentTab?.incognito == true).orEmpty().split(';').mapNotNull { p ->
        val t = p.trim(); val eq = t.indexOf('=')
        if (eq <= 0) null else t.substring(0, eq) to t.substring(eq + 1)
    }
}


fun BrowserViewModel.setCookie(name: String, value: String) {
    val url = currentPage()?.url?.takeIf { it.startsWith("http") } ?: return
    engine.setCookie(url, "$name=$value; Path=/; Max-Age=31536000", currentTab?.incognito == true)
}


fun BrowserViewModel.deleteCookie(name: String) {
    val host = currentHost() ?: return
    engine.deleteCookie(host, name, currentTab?.incognito == true)
}


fun BrowserViewModel.setTabUserAgent(ua: String?) {
    val id = currentId ?: return
    engine.setUserAgent(id, ua)
    emit(BrowserEvent.Message(if (ua == null) "Normal user agent" else "This tab now identifies as: ${ua.take(60)}…"))
}


fun BrowserViewModel.setAutoRefresh(seconds: Int) {
    refreshJob?.cancel()
    _autoRefresh.value = seconds
    val id = currentId ?: return
    if (seconds <= 0) return
    refreshJob = viewModelScope.launch {
        while (true) { kotlinx.coroutines.delay(seconds * 1000L); engine.peek(id)?.reload() ?: break }
    }
    emit(BrowserEvent.Message("Reloading this tab every $seconds s"))
}


fun BrowserViewModel.shareText(text: String, fileName: String, mime: String = "text/plain") = emit(BrowserEvent.ShareText(text, fileName, mime))


internal fun BrowserViewModel.unquote(raw: String?): String = runCatching {
    if (raw == null || raw == "null") "" else if (raw.startsWith("\"")) org.json.JSONTokener(raw).nextValue() as String else raw
}.getOrDefault(raw.orEmpty())

/** Why the blocker decides what it does for [url] on the open page (the rule behind a block, or why it passed). */
fun BrowserViewModel.explainRequest(url: String): com.kaivoflow.core.browser.AdBlocker.Explanation {
    val s = settings.value
    val page = com.kaivoflow.core.browser.UrlResolver.hostOf(currentTab?.let { _pages.value[it.id]?.url })
    val aggressive = com.kaivoflow.core.browser.SiteRules.effective(s, page).adLevel == com.kaivoflow.core.browser.AdBlockLevel.Aggressive
    return adBlockRepo.current.explain(url, page, s.adBlockWhitelist, com.kaivoflow.core.browser.ResourceType.guess(url, null), aggressive)
}

/** Adds an exception to the person's own rules so this address is never blocked again. */
fun BrowserViewModel.allowRequest(url: String) {
    val host = com.kaivoflow.core.browser.UrlResolver.hostOf(url) ?: return
    val rule = "@@||$host^"
    settingsStore.update { s -> if (s.customBlockRules.lineSequence().any { it.trim() == rule }) s else s.copy(customBlockRules = (s.customBlockRules.trimEnd() + "\n" + rule).trimStart()) }
    toast("$host is allowed from now on (in Your own rules)")
}

/**
 * "This site doesn't work": a short report of what Shields did on [host] (settings, blocked hosts, the rules behind
 * them, the WebView version), shared only where the person chooses. Holds no cookies, form data or full addresses.
 */
fun BrowserViewModel.reportBrokenSite(host: String) {
    val s = settings.value
    val rule = com.kaivoflow.core.browser.SiteRules.effective(s, host)
    val blocked = devTabId()?.let { id -> com.kaivoflow.feature.browser.engine.DevLog.network(id).filter { it.blocked }.map { it.url } }.orEmpty()
    val webView = runCatching { androidx.webkit.WebViewCompat.getCurrentWebViewPackage(engine.app)?.versionName }.getOrNull() ?: "?"
    val report = buildString {
        append("Site not working: ").append(host).append('\n')
        append("Android ").append(android.os.Build.VERSION.RELEASE).append(" · WebView ").append(webView).append('\n')
        append("Shields: ").append(if (rule.shieldsUp) "up" else "down")
        append(" · level ").append(rule.adLevel.name).append(" · cookies ").append(rule.cookies.name)
        append(" · fingerprinting ").append(if (rule.fingerprint) "blocked" else "allowed").append('\n')
        append("Lists on: ").append(s.filterLists.filter { it.enabled }.joinToString { it.name }).append('\n')
        append("Blocked requests: ").append(blocked.size).append('\n')
        blocked.groupBy { com.kaivoflow.core.browser.UrlResolver.hostOf(it) ?: "?" }.entries.sortedByDescending { it.value.size }.take(25).forEach { (h, list) ->
            append("  ").append(h).append(" ×").append(list.size)
            explainRequest(list.first()).rule?.let { append("   ").append(it) }
            append('\n')
        }
    }
    emit(BrowserEvent.ShareText(report, "site-report-$host.txt", "text/plain"))
}
