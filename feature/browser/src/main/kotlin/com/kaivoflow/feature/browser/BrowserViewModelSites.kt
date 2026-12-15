package com.kaivoflow.feature.browser

import com.kaivoflow.feature.browser.engine.refreshSite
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

// Per-site settings: permissions, user agent, blocking, scripts for one site.
// Part of BrowserViewModel, kept in its own file. Extension functions: they work on the class itself.


fun BrowserViewModel.currentHost(): String? = UrlResolver.hostOf(currentPage()?.url)


fun BrowserViewModel.openSitePanel() { currentHost()?.let { openSheet(BrowserSheet.Site(it)) } }


/** Changes [host]'s own rule; open tabs on that site pick it up straight away. */
fun BrowserViewModel.updateSiteRule(host: String, reload: Boolean = true, change: (com.kaivoflow.core.browser.SiteRule) -> com.kaivoflow.core.browser.SiteRule) {
    settingsStore.update { it.copy(siteRules = com.kaivoflow.core.browser.SiteRules.upsert(it.siteRules, host, change)) }
    // The engine sees the new settings on the next frame; re-apply then.
    viewModelScope.launch {
        kotlinx.coroutines.delay(60)
        _tabs.value.tabs.filter { t -> UrlResolver.hostOf(_pages.value[t.id]?.url)?.let { h -> h == host || h.endsWith(".$host") } == true }
            .forEach { engine.refreshSite(it.id, reload && it.id == currentId) }
    }
}


fun BrowserViewModel.resetSite(host: String) {
    settingsStore.update { it.copy(siteRules = com.kaivoflow.core.browser.SiteRules.remove(it.siteRules, host), adBlockWhitelist = it.adBlockWhitelist - host, maskExceptions = it.maskExceptions - host) }
    currentId?.let { id -> viewModelScope.launch { kotlinx.coroutines.delay(60); engine.refreshSite(id, true) } }
    emit(BrowserEvent.Message("$host uses your normal settings again"))
}


fun BrowserViewModel.setSiteAdBlock(host: String, on: Boolean) {
    settingsStore.update { it.copy(adBlockWhitelist = if (on) it.adBlockWhitelist - host else it.adBlockWhitelist + host) }
    currentId?.let { engine.peek(it)?.reload() }
}


fun BrowserViewModel.setSiteMask(host: String, on: Boolean) {
    settingsStore.update { it.copy(maskExceptions = if (on) it.maskExceptions - host else it.maskExceptions + host) }
    currentId?.let { engine.setMaskForTab(it, on) }
    _maskTick.update { it + 1 }
}


fun BrowserViewModel.clearSiteCookies(host: String) {
    val n = engine.clearSiteCookies(host, currentTab?.incognito == true)
    emit(BrowserEvent.Message(if (n > 0) "Removed $n cookies for $host — you may be signed out" else "No cookies stored for $host"))
}


fun BrowserViewModel.clearSiteData(host: String) {
    clearSiteCookies(host)
    currentId?.let { engine.evaluate(it, "try{localStorage.clear();sessionStorage.clear();indexedDB.databases&&indexedDB.databases().then(function(l){l.forEach(function(d){indexedDB.deleteDatabase(d.name);});});}catch(e){}") }
    currentId?.let { engine.peek(it)?.reload() }
}


/** Cookies of the current site as a cookies.txt file (for yt-dlp, curl, another browser). */
fun BrowserViewModel.exportSiteCookies(host: String) {
    val url = currentPage()?.url ?: "https://$host/"
    val header = engine.cookieFor(url, currentTab?.incognito == true)
    if (header.isNullOrBlank()) { emit(BrowserEvent.Message("No cookies to export for $host")); return }
    val list = com.kaivoflow.core.browser.CookieFile.fromHeader(host, header, System.currentTimeMillis() / 1000)
    emit(BrowserEvent.ShareText(com.kaivoflow.core.browser.CookieFile.toNetscape(list), "cookies-$host.txt", "text/plain"))
}


fun BrowserViewModel.importCookies(text: String) {
    val list = com.kaivoflow.core.browser.CookieFile.parse(text)
    if (list.isEmpty()) { emit(BrowserEvent.Message("No cookies found in that file")); return }
    val n = engine.importCookies(list)
    val hosts = com.kaivoflow.core.browser.CookieFile.hosts(list)
    emit(BrowserEvent.Message("Imported $n cookies for ${hosts.size} site(s)", "Reload") { currentId?.let { engine.peek(it)?.reload() } })
}
