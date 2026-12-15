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

// Long press menu and page tools: links, images, save page, reader, translate and more.
// Part of BrowserViewModel, kept in its own file. Extension functions: they work on the class itself.


fun BrowserViewModel.runLongPress(item: com.kaivoflow.core.browser.LongPressItem, hit: HitInfo) {
    val link = hit.linkUrl
    val image = hit.imageUrl
    val video = hit.videoUrl
    val tabId = currentId
    dismissSheet()
    when (item) {
        com.kaivoflow.core.browser.LongPressItem.OpenInDownloadEditor -> link?.let { requestDownloadOfLink(it, false) }
        com.kaivoflow.core.browser.LongPressItem.Preview -> link?.let { _sheet.value = BrowserSheet.Preview(it, false) }
        com.kaivoflow.core.browser.LongPressItem.PreviewNoImages -> link?.let { _sheet.value = BrowserSheet.Preview(it, true) }
        com.kaivoflow.core.browser.LongPressItem.HideElement -> hideElement(hit, hit.chain.firstOrNull()?.selector)
        com.kaivoflow.core.browser.LongPressItem.HideElementPanel -> _sheet.value = BrowserSheet.HideElement(hit)
        com.kaivoflow.core.browser.LongPressItem.OpenInApp -> link?.let { launchExternal(it) }
        com.kaivoflow.core.browser.LongPressItem.OpenInNewTab -> link?.let { newTab(it, select = !settings.value.openLinksInBackground, afterCurrent = true) }
        com.kaivoflow.core.browser.LongPressItem.OpenInBackgroundTab -> link?.let {
            newTab(it, select = false, afterCurrent = true)
            emit(BrowserEvent.Message("Opened in background", "Show") { _tabs.value.tabs.lastOrNull { t -> t.url == it }?.let { t -> selectTab(t.id) } })
        }
        com.kaivoflow.core.browser.LongPressItem.OpenInPrivateTab -> link?.let { newTab(it, incognito = true) }
        com.kaivoflow.core.browser.LongPressItem.OpenInGroup -> link?.let { _sheet.value = BrowserSheet.GroupPicker(it, null) }
        com.kaivoflow.core.browser.LongPressItem.CopyLinkText -> (hit.linkText ?: link)?.let { emit(BrowserEvent.Copy(it)); emit(BrowserEvent.Message("Copied")) }
        com.kaivoflow.core.browser.LongPressItem.CopyLink -> link?.let { emit(BrowserEvent.Copy(it)); emit(BrowserEvent.Message("Link copied")) }
        com.kaivoflow.core.browser.LongPressItem.ShareLink -> link?.let { share(it, hit.linkText) }
        com.kaivoflow.core.browser.LongPressItem.DownloadVideo -> {
            val src = video?.takeIf { it.startsWith("http") }
            if (src != null) requestDownloadOfLink(src, false)
            else { emit(BrowserEvent.Message("This video streams in pieces; pick it from Files found")); openSheet(BrowserSheet.Captured) }
        }
        com.kaivoflow.core.browser.LongPressItem.PlayVideoFullscreen -> tabId?.let { engine.evaluate(it, com.kaivoflow.feature.browser.engine.PageScripts.video("v.scrollIntoView({block: 'center'}); v.play();")); emit(BrowserEvent.Message("Playing — tap the video's full-screen button for the video tools")) }
        com.kaivoflow.core.browser.LongPressItem.CopyVideoLink -> video?.let { emit(BrowserEvent.Copy(it)); emit(BrowserEvent.Message("Video link copied")) }
        com.kaivoflow.core.browser.LongPressItem.PreviewImage -> image?.let { _sheet.value = BrowserSheet.Preview(it, false) }
        com.kaivoflow.core.browser.LongPressItem.ViewImage -> image?.let { newTab(it, afterCurrent = true) }
        com.kaivoflow.core.browser.LongPressItem.DownloadImage -> image?.let { if (it.startsWith("data:")) saveDataImage(it) else requestDownloadOfLink(it, true) }
        com.kaivoflow.core.browser.LongPressItem.SearchByImage -> image?.takeIf { it.startsWith("http") }?.let { newTab("https://www.google.com/searchbyimage?image_url=" + Uri.encode(it) + "&client=app", afterCurrent = true) }
        com.kaivoflow.core.browser.LongPressItem.CopyImageLink -> image?.let { emit(BrowserEvent.Copy(it)); emit(BrowserEvent.Message("Image link copied")) }
        com.kaivoflow.core.browser.LongPressItem.ShareImageLink -> image?.let { share(it, null) }
        com.kaivoflow.core.browser.LongPressItem.ShareImage -> image?.let { shareImage(it) }
        com.kaivoflow.core.browser.LongPressItem.OpenInGoogleLens -> image?.takeIf { it.startsWith("http") }?.let { newTab("https://lens.google.com/uploadbyurl?url=" + Uri.encode(it), afterCurrent = true) }
        com.kaivoflow.core.browser.LongPressItem.UnmaskMedia -> tabId?.let { engine.evaluate(it, com.kaivoflow.feature.browser.engine.PageScripts.revealAt()) }
    }
}


fun BrowserViewModel.saveLongPressMenu(order: List<com.kaivoflow.core.browser.LongPressItem>, hidden: Set<com.kaivoflow.core.browser.LongPressItem>) {
    settingsStore.update { it.copy(longPressOrder = order.map { i -> i.name }, longPressHidden = hidden.map { i -> i.name }.toSet()) }
}


fun BrowserViewModel.resetLongPressMenu() = settingsStore.update { it.copy(longPressOrder = emptyList(), longPressHidden = emptySet()) }


/** Hides the element now and remembers it for the site (as a cosmetic rule). */
fun BrowserViewModel.hideElement(hit: HitInfo, selector: String?) {
    dismissSheet()
    val sel = selector ?: return
    val host = UrlResolver.hostOf(hit.pageUrl) ?: return
    currentId?.let { engine.evaluate(it, com.kaivoflow.feature.browser.engine.PageScripts.hideSelector(sel)) }
    adBlockRepo.hideOnSite(host, sel)
    emit(BrowserEvent.Message("Hidden on $host", "Undo") {
        settingsStore.update { s -> s.copy(customBlockRules = s.customBlockRules.lines().filterNot { it.trim() == "$host##$sel" }.joinToString("\n")) }
        currentId?.let { engine.peek(it)?.reload() }
    })
}


/** Media mask for the current tab (instant) or the whole site (remembered). */
fun BrowserViewModel.toggleMask() {
    val id = currentId ?: return
    val on = !engine.isMaskOn(id)
    if (on && !settings.value.mediaMask) settingsStore.update { it.copy(mediaMask = true) }
    engine.setMaskForTab(id, on)
    _maskTick.update { it + 1 }
    emit(BrowserEvent.Message(if (on) "Media mask on" else "Media mask off for this tab"))
}


fun BrowserViewModel.toggleMaskForSite() {
    val host = UrlResolver.hostOf(currentPage()?.url) ?: return
    val excepted = com.kaivoflow.core.browser.AdBlocker.isListed(host, settings.value.maskExceptions)
    settingsStore.update { it.copy(maskExceptions = if (excepted) it.maskExceptions - host else it.maskExceptions + host) }
    currentId?.let { engine.setMaskForTab(it, excepted) }
    _maskTick.update { it + 1 }
    emit(BrowserEvent.Message(if (excepted) "Media mask on for $host" else "Media never masked on $host"))
}


fun BrowserViewModel.isMaskOn(): Boolean = currentId?.let(engine::isMaskOn) ?: false


/** Collects every file link on the page into the captured list. */
fun BrowserViewModel.grabPageFiles() {
    val id = currentId ?: return
    dismissSheet()
    engine.evaluate(id, com.kaivoflow.feature.browser.engine.PageScripts.GRAB_ALL) { raw ->
        val arr = runCatching { org.json.JSONArray(org.json.JSONTokener(raw ?: "\"[]\"").nextValue() as String) }.getOrNull() ?: return@evaluate
        val s = settings.value
        val custom = com.kaivoflow.core.browser.CustomExtensions.parse(s.customCaptureExtensions)
        var added = 0
        for (i in 0 until arr.length()) {
            val pair = arr.optJSONArray(i) ?: continue
            val url = pair.optString(0)
            val tag = pair.optString(1)
            val mime = when (tag) { "video" -> "video/*"; "audio" -> "audio/*"; "img" -> "image/*"; else -> null }
            val kind = MediaSniffer.shouldCapture(url, mime, com.kaivoflow.core.browser.MediaKind.entries.toSet() - com.kaivoflow.core.browser.MediaKind.Other, custom) ?: continue
            val before = _captures.value[id]?.count ?: 0
            onMediaFoundKind(id, url, mime, kind)
            if ((_captures.value[id]?.count ?: 0) > before) added++
        }
        emit(BrowserEvent.Message(if (added > 0) "$added files found" else "No new files on this page"))
        openSheet(BrowserSheet.Captured)
    }
}


fun BrowserViewModel.openReader() {
    val id = currentId ?: return
    val url = currentPage()?.url ?: return
    dismissSheet()
    engine.evaluate(id, com.kaivoflow.feature.browser.engine.PageScripts.READER_EXTRACT) { raw ->
        val json = runCatching { org.json.JSONObject(org.json.JSONTokener(raw ?: "\"{}\"").nextValue() as String) }.getOrNull()
        val parts = json?.optJSONArray("parts")
        if (json == null || parts == null || parts.length() == 0) { emit(BrowserEvent.Message("No article found on this page")); return@evaluate }
        val blocks = (0 until parts.length()).mapNotNull { i -> parts.optJSONObject(i)?.let { it.optString("t") to it.optString("v") } }
        _sheet.value = BrowserSheet.Reader(ReaderArticle(json.optString("title"), json.optString("site"), json.optString("image").takeIf { it.startsWith("http") }, blocks, url))
    }
}


/** Fetches each page, finds every file it links to and lists them in Files found. */
fun BrowserViewModel.grabUrls(urls: List<String>, done: () -> Unit) {
    val id = currentId ?: return done()
    val ua = currentTab?.let { engine.peek(it.id)?.settings?.userAgentString } ?: "Mozilla/5.0 (Android)"
    viewModelScope.launch {
        val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val attr = Regex("(?:href|src|data-src|content)\\s*=\\s*[\"']([^\"'#]+)[\"']", RegexOption.IGNORE_CASE)
            urls.flatMap { page ->
                runCatching {
                    val conn = java.net.URL(page).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 10_000; conn.readTimeout = 15_000
                    conn.setRequestProperty("User-Agent", ua)
                    engine.cookieFor(page)?.let { conn.setRequestProperty("Cookie", it) }
                    val html = conn.inputStream.use { it.readBytes().decodeToString() }
                    attr.findAll(html).map { m -> com.kaivoflow.core.browser.HlsParser.run { java.net.URI(page).resolve(m.groupValues[1].trim().replace(" ", "%20")).toString() } to page }.toList()
                }.getOrDefault(emptyList())
            }
        }
        val all = com.kaivoflow.core.browser.MediaKind.entries.toSet() - com.kaivoflow.core.browser.MediaKind.Other - com.kaivoflow.core.browser.MediaKind.Image
        var added = 0
        found.distinctBy { it.first }.forEach { (url, _) ->
            val kind = MediaSniffer.shouldCapture(url, null, all) ?: return@forEach
            val before = _captures.value[id]?.count ?: 0
            onMediaFoundKind(id, url, null, kind)
            if ((_captures.value[id]?.count ?: 0) > before) added++
        }
        done()
        emit(BrowserEvent.Message(if (added > 0) "$added files found on ${urls.size} page(s)" else "No files found"))
        if (added > 0) openSheet(BrowserSheet.Captured)
    }
}


/** Saves the page as a web archive that opens offline. */
fun BrowserViewModel.savePage(dir: java.io.File) {
    val id = currentId ?: return
    val page = currentPage() ?: return
    dismissSheet()
    dir.mkdirs()
    val name = MediaSniffer.sanitize(page.title.ifBlank { UrlResolver.hostOf(page.url) ?: "page" }).take(80) + "-" + System.currentTimeMillis() + ".mht"
    engine.peek(id)?.saveWebArchive(java.io.File(dir, name).absolutePath, false) { path ->
        emit(BrowserEvent.Message(if (path != null) "Page saved for offline reading" else "Couldn't save this page", if (path != null) "Saved pages" else null) {
            openSheet(BrowserSheet.Library(showHistory = false, saved = true))
        })
    }
}


fun BrowserViewModel.bookmarkAllTabs() {
    val now = System.currentTimeMillis()
    val pages = _tabs.value.tabs.filterNot { it.incognito }.mapNotNull { t -> _pages.value[t.id]?.takeUnless { it.isStartPage } }
    libraryStore.updateLibrary { lib -> pages.fold(lib) { acc, p -> if (acc.isBookmarked(p.url)) acc else acc.toggleBookmark(p.url, p.title, now) } }
    dismissSheet()
    emit(BrowserEvent.Message("${pages.size} tabs bookmarked"))
}


fun BrowserViewModel.openLinksFromClipboard(text: String?) {
    dismissSheet()
    val links = Regex("https?://[^\\s\"'<>]+").findAll(text.orEmpty()).map { it.value.trimEnd('.', ',', ')') }.distinct().take(30).toList()
    if (links.isEmpty()) { emit(BrowserEvent.Message("No links in the clipboard")); return }
    links.forEach { newTab(it, select = false, afterCurrent = true) }
    emit(BrowserEvent.Message("Opened ${links.size} tabs", "Tabs") { openSheet(BrowserSheet.Tabs) })
}


fun BrowserViewModel.addToHomeScreen() {
    val page = currentPage()?.takeUnless { it.isStartPage } ?: return
    dismissSheet()
    emit(BrowserEvent.PinShortcut(page.url, page.title.ifBlank { UrlResolver.hostOf(page.url) ?: "Page" }))
}


fun BrowserViewModel.videoCommand(js: String, callback: ((String?) -> Unit)? = null) {
    val id = currentId ?: return
    engine.evaluate(id, com.kaivoflow.feature.browser.engine.PageScripts.video(js), callback)
}


fun BrowserViewModel.downloadCurrentVideo() {
    videoCommand("") { raw ->
        val src = runCatching { org.json.JSONObject(org.json.JSONTokener(raw ?: "\"{}\"").nextValue() as String).optString("src") }.getOrNull()
        if (src != null && src.startsWith("http")) requestDownloadOfLink(src, false)
        else { onHideFullscreen(); openSheet(BrowserSheet.Captured) }
    }
}


internal fun BrowserViewModel.saveDataImage(dataUrl: String) {
    viewModelScope.launch {
        val mime = dataUrl.substringAfter("data:").substringBefore(';')
        downloads.saveDataUrl(dataUrl, "image-${System.currentTimeMillis()}." + (MediaSniffer.extensionForMime(mime) ?: "png"), mime, settings.value)
            .onSuccess { emit(BrowserEvent.Message("Saved to $it")) }
    }
}


internal fun BrowserViewModel.shareImage(url: String) {
    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val result = runCatching {
            val dir = java.io.File(shareDir ?: return@launch, "").apply { mkdirs() }
            val ext = MediaSniffer.extensionOf(url) ?: "jpg"
            val file = java.io.File(dir, "image-${System.currentTimeMillis()}.$ext")
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            conn.setRequestProperty("User-Agent", currentTab?.let { engine.peek(it.id)?.settings?.userAgentString } ?: "Mozilla/5.0")
            engine.cookieFor(url)?.let { conn.setRequestProperty("Cookie", it) }
            conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
            file to (conn.contentType ?: "image/*")
        }
        result.onSuccess { (file, mime) -> shareProvider?.invoke(file)?.let { uri -> emit(BrowserEvent.ShareFile(uri, mime)) } }
            .onFailure { emit(BrowserEvent.Message("Couldn't share the image")) }
    }
}
