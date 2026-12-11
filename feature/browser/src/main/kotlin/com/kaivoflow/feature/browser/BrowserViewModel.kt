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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.UUID
import javax.inject.Inject

/** What one tab's page is doing right now. Not persisted. */
data class PageState(
    val url: String = BrowserSettings.HOMEPAGE_START,
    val title: String = "",
    val progress: Int = 100,
    val loading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val favicon: Bitmap? = null,
    val blocked: Int = 0,
) {
    val secure: Boolean get() = url.startsWith("https://")
    val isStartPage: Boolean get() = UrlResolver.isInternal(url)
}

/** A download waiting for the person to confirm name and folder. */
data class DownloadDraft(
    val url: String,
    val fileName: String,
    val kind: MediaKind,
    val mime: String?,
    val sizeBytes: Long?,
    val referer: String?,
    val userAgent: String?,
    val isBlob: Boolean = false,
    val tabId: String? = null,
    val parts: Int? = null,
    val wifiOnly: Boolean = false,
    val scheduledAt: Long = 0,
    val checksum: String? = null,
    /** Name built from the page title, and the name the server / address gives; the editor can switch. */
    val titleName: String? = null,
    val urlName: String? = null,
    /** Add to the list without starting ("Later"). */
    val startPaused: Boolean = false,
    /** The person already chose what to do about an existing download of the same file. */
    val duplicateResolved: Boolean = false,
)

/** What to do when the same file (or link) is already in the downloads list. */
enum class DuplicateChoice(val label: String) {
    Numbered("Add with numbered file name"),
    Overwrite("Overwrite existing file"),
    OverwriteRemove("Overwrite existing file and remove old download link"),
    UpdateLink("Update existing download link"),
    Cancel("Cancel"),
}

/** The one sheet or dialog on screen. Only one at a time keeps the browser calm. */
sealed interface BrowserSheet {
    data object None : BrowserSheet
    data object Menu : BrowserSheet
    data object Tabs : BrowserSheet
    data object Captured : BrowserSheet
    data class Download(val draft: DownloadDraft) : BrowserSheet
    data class LongPress(val hit: HitInfo) : BrowserSheet
    data class Library(val showHistory: Boolean, val saved: Boolean = false) : BrowserSheet
    data object ClearData : BrowserSheet
    data class Ssl(val handler: SslErrorHandler, val error: SslError) : BrowserSheet
    data class SitePermissionAsk(val origin: String, val what: String, val onAnswer: (Boolean) -> Unit) : BrowserSheet
    data class ExternalApp(val url: String) : BrowserSheet
    data object Downloads : BrowserSheet
    data object LongPressEditor : BrowserSheet
    data class HideElement(val hit: HitInfo) : BrowserSheet
    data class Preview(val url: String, val blockImages: Boolean) : BrowserSheet
    data class Reader(val article: ReaderArticle) : BrowserSheet
    data object UserScripts : BrowserSheet
    data object Grabber : BrowserSheet
    data class GroupPicker(val url: String?, val tabId: String?) : BrowserSheet
    /** Per-site panel: what is blocked, and every setting for this site. */
    data class Site(val host: String) : BrowserSheet
    data object Passwords : BrowserSheet
    data class SavePassword(val host: String, val username: String, val password: String, val update: Boolean) : BrowserSheet
    data class Qr(val text: String, val title: String) : BrowserSheet
    data class QrResult(val text: String) : BrowserSheet
    /** Automation hub: site scripts and recorded automations. [tab] 0 = scripts, 1 = recordings. */
    data class Automation(val tab: Int = 0) : BrowserSheet
    /** Developer tools ("god mode"): console, network, storage, cookies, page info and power tools. */
    data object DevTools : BrowserSheet
    data class Duplicate(val draft: DownloadDraft, val existingId: String, val existingName: String) : BrowserSheet
    data class PermissionAsk(val host: String, val what: String, val onAnswer: (allow: Boolean, remember: Boolean) -> Unit) : BrowserSheet
}

/** "Sign in as …" chip shown over a page that has a password field and saved logins for its site. */
data class LoginChip(val tabId: String, val host: String, val logins: List<com.kaivoflow.core.browser.SavedLogin>)

/** A page reduced to its readable content, for reader mode. */
data class ReaderArticle(val title: String, val site: String, val image: String?, val blocks: List<Pair<String, String>>, val url: String)

sealed interface BrowserEvent {
    data class Message(val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null) : BrowserEvent
    data class Launch(val intent: Intent) : BrowserEvent
    data class Copy(val text: String) : BrowserEvent
    data class FileChooser(val intent: Intent) : BrowserEvent
    data class RuntimePermissions(val permissions: List<String>, val onResult: (Boolean) -> Unit) : BrowserEvent
    data object Exit : BrowserEvent
    data class ShareFile(val uri: Uri, val mime: String) : BrowserEvent
    data class Speak(val text: String?) : BrowserEvent
    data class PinShortcut(val url: String, val title: String) : BrowserEvent
    /** Ask for the screen lock (fingerprint, face or PIN) before showing or filling a password. */
    data class Authenticate(val reason: String, val onResult: (Boolean) -> Unit) : BrowserEvent
    data object ScanQr : BrowserEvent
    data class SaveImage(val bitmap: Bitmap, val name: String) : BrowserEvent
    data class ShareText(val text: String, val fileName: String, val mime: String) : BrowserEvent
    /** Open the current tab in the floating window over other apps. */
    data object FloatWindow : BrowserEvent
    /** Enter picture-in-picture with this aspect ratio (width / height). */
    data class EnterPip(val ratio: Float) : BrowserEvent
}

data class FindState(val query: String = "", val active: Int = 0, val total: Int = 0)

@HiltViewModel
class BrowserViewModel @Inject constructor(
    private val settingsStore: BrowserSettingsStore,
    private val libraryStore: BrowserLibraryStore,
    val engine: BrowserEngine,
    private val downloads: DownloadStarter,
    val downloadEngine: com.kaivoflow.feature.browser.download.DownloadEngine,
    private val adBlockRepo: AdBlockRepository,
    val passwords: com.kaivoflow.feature.browser.data.PasswordStore,
    val scriptHost: com.kaivoflow.feature.browser.scripts.ScriptHost,
    val recordings: com.kaivoflow.feature.browser.automation.RecordingStore,
    val runner: com.kaivoflow.feature.browser.automation.RpaRunner,
) : ViewModel(), EngineListener {

    val settings: StateFlow<BrowserSettings> = settingsStore.settings
    val library: StateFlow<BrowserLibrary> = libraryStore.library
    val adRuleCount: StateFlow<Int> = adBlockRepo.ruleCount

    private val _tabs = MutableStateFlow(TabsState())
    val tabs: StateFlow<TabsState> = _tabs.asStateFlow()

    private val _pages = MutableStateFlow<Map<String, PageState>>(emptyMap())
    val pages: StateFlow<Map<String, PageState>> = _pages.asStateFlow()

    private val _captures = MutableStateFlow<Map<String, CaptureList>>(emptyMap())
    val captures: StateFlow<Map<String, CaptureList>> = _captures.asStateFlow()

    private val _captureFilter = MutableStateFlow(CaptureFilter())
    val captureFilter: StateFlow<CaptureFilter> = _captureFilter.asStateFlow()

    private val _sheet = MutableStateFlow<BrowserSheet>(BrowserSheet.None)
    val sheet: StateFlow<BrowserSheet> = _sheet.asStateFlow()

    private val _find = MutableStateFlow<FindState?>(null)
    val find: StateFlow<FindState?> = _find.asStateFlow()

    private val _fullscreen = MutableStateFlow<Pair<View, WebChromeClient.CustomViewCallback>?>(null)
    val fullscreen: StateFlow<Pair<View, WebChromeClient.CustomViewCallback>?> = _fullscreen.asStateFlow()

    private val _events = MutableSharedFlow<BrowserEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<BrowserEvent> = _events.asSharedFlow()

    /** Incremented to make the badge pulse when something new is captured. */
    private val _capturePulse = MutableStateFlow(0)
    val capturePulse: StateFlow<Int> = _capturePulse.asStateFlow()

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    /** Which tab opened each pop-up, so a download from it can be named after the original page. */
    private val popupOpener = HashMap<String, String>()
    private val probeLimit = Semaphore(6)
    private val probed = HashSet<String>()

    init {
        engine.listener = this
        val s = settingsStore.settings.value
        val saved = libraryStore.savedTabs.value
        _tabs.value = if (s.restoreTabs && saved.tabs.isNotEmpty()) saved else TabsState()
        _pages.value = _tabs.value.tabs.associate { it.id to PageState(url = it.url, title = it.title) }
        // Tabs nobody opened for a long time are closed (if the person asked for that).
        val (pruned, stale) = _tabs.value.closeInactive(System.currentTimeMillis(), s.closeInactiveTabsDays)
        if (stale.isNotEmpty()) { _tabs.value = pruned; _pages.update { it - stale.toSet() } }
        if (_tabs.value.tabs.isEmpty()) newTab(select = true)
        _tabs.drop(1).onEach { libraryStore.saveTabs(it) }.launchIn(viewModelScope)
        if (stale.isNotEmpty()) emit(BrowserEvent.Message("Closed ${stale.size} tabs you hadn't used in ${s.closeInactiveTabsDays} days"))
    }

    private val _loginChip = MutableStateFlow<LoginChip?>(null)
    val loginChip: StateFlow<LoginChip?> = _loginChip.asStateFlow()
    private var unlockedUntil = 0L

    private val _pipFill = MutableStateFlow(false)
    /** The page's video was stretched over the page for picture-in-picture (outside full-screen). */
    val pipFill: StateFlow<Boolean> = _pipFill.asStateFlow()

    // region Tabs & navigation

    val currentTab: BrowserTab? get() = _tabs.value.selected
    private val currentId: String? get() = _tabs.value.selectedId

    fun newTab(url: String? = null, incognito: Boolean = currentTab?.incognito ?: false, select: Boolean = true, afterCurrent: Boolean = false): String {
        val now = System.currentTimeMillis()
        val tab = BrowserTab(
            id = UUID.randomUUID().toString(),
            url = url ?: settings.value.homepage,
            incognito = incognito,
            desktopMode = settings.value.desktopModePersistent && (currentTab?.desktopMode ?: false),
            openedAt = now,
            lastActiveAt = now,
        )
        _tabs.update { it.open(tab, select = select, afterCurrent = afterCurrent) }
        _pages.update { it + (tab.id to PageState(url = tab.url)) }
        engine.register(tab)
        return tab.id
    }

    private val _thumbs = MutableStateFlow<Map<String, androidx.compose.ui.graphics.ImageBitmap>>(emptyMap())
    /** Pictures of tabs for the tab switcher, taken when a tab is left or the switcher opens. */
    val thumbs: StateFlow<Map<String, androidx.compose.ui.graphics.ImageBitmap>> = _thumbs.asStateFlow()

    /** Takes a picture of [tabId] (default: the showing tab) for the switcher. Start pages need none. */
    fun captureThumb(tabId: String? = currentId) {
        val id = tabId ?: return
        if (_pages.value[id]?.isStartPage == true) { _thumbs.update { it - id }; return }
        engine.thumbnail(id)?.let { bmp -> _thumbs.update { it + (id to bmp.asImageBitmap()) } }
    }

    /** A group to open in the tab switcher when it next appears (from the group bar's "show all"). */
    var groupToOpen: String? = null

    fun openGroupInSwitcher(groupId: String) { groupToOpen = groupId; openSheet(BrowserSheet.Tabs) }

    fun reorderTab(tabId: String, targetId: String, after: Boolean) = _tabs.update { it.reorder(tabId, targetId, after) }

    fun selectTab(id: String) {
        if (id != currentId) captureThumb()
        _tabs.update { it.select(id, System.currentTimeMillis()) }
        _find.value = null
    }

    fun switchNeighbour(step: Int) {
        val before = currentId
        captureThumb()
        _tabs.update { it.neighbour(step) }
        if (before != currentId) _find.value = null
    }

    fun closeTab(id: String) {
        val tab = _tabs.value.tabs.firstOrNull { it.id == id } ?: return
        _tabs.update { it.close(id) }
        engine.destroy(id)
        _pages.update { it - id }
        _captures.update { it - id }
        _thumbs.update { it - id }
        if (_tabs.value.tabs.isEmpty()) newTab(incognito = false)
        if (settings.value.showTabClosedUndo && !tab.incognito) {
            emit(BrowserEvent.Message("Tab closed", "Undo") { undoCloseTab() })
        }
    }

    fun undoCloseTab() {
        val restored = _tabs.value.recentlyClosed.firstOrNull()?.second ?: return
        // A fresh tab opened only to avoid an empty strip is replaced by the restored one.
        val placeholder = _tabs.value.tabs.singleOrNull()?.takeIf { _pages.value[it.id]?.isStartPage == true }
        _tabs.update { it.undoClose() }
        _pages.update { it + (restored.id to PageState(url = restored.url, title = restored.title)) }
        engine.register(restored)
        placeholder?.let { p -> if (p.id != restored.id) { _tabs.update { it.close(p.id).copy(recentlyClosed = it.recentlyClosed.drop(1)) }; _pages.update { it - p.id } } }
    }

    fun closeAllTabs(incognito: Boolean?) {
        val ids = _tabs.value.tabs.filter { incognito == null || it.incognito == incognito }.map { it.id }
        ids.forEach(engine::destroy)
        _tabs.update { it.closeAll(incognito) }
        _pages.update { it - ids.toSet() }
        _captures.update { it - ids.toSet() }
        if (_tabs.value.tabs.isEmpty()) newTab(incognito = false)
    }

    fun closeOtherTabs(keep: String) {
        val ids = _tabs.value.tabs.filter { it.id != keep }.map { it.id }
        ids.forEach(engine::destroy)
        _tabs.update { it.closeOthers(keep) }
        _pages.update { it - ids.toSet() }
    }

    fun moveTab(from: Int, to: Int) = _tabs.update { it.move(from, to) }

    /** Address bar submit. */
    fun navigate(input: String) {
        val tab = currentTab ?: return
        val engineChoice = if (tab.incognito) settings.value.incognitoSearchEngine else settings.value.searchEngine
        val url = UrlResolver.resolve(input, engineChoice, settings.value.customSearchUrl)
        openIn(tab.id, url)
        // Typing an address while recording for the RPA studio is a "Go to web page" step.
        if (rpaRequest != null && _rpaRecording.value?.tabId == tab.id && url.startsWith("http")) {
            onRpaStep(org.json.JSONObject().put("rpa", 1).put("kind", "WebOpen").put("url", url).toString())
        }
    }

    fun openIn(tabId: String, url: String) {
        _tabs.update { s -> s.update(tabId) { it.copy(url = url) } }
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).copy(url = url, loading = !UrlResolver.isInternal(url), progress = 5)) }
        if (UrlResolver.isInternal(url)) return
        val tab = _tabs.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (engine.peek(tabId) == null) engine.obtain(tab) else engine.load(tabId, url)
    }

    fun goHome() { currentId?.let { openIn(it, BrowserSettings.HOMEPAGE_START) } }

    fun reloadOrStop() {
        val id = currentId ?: return
        val view = engine.peek(id) ?: return
        if (_pages.value[id]?.loading == true) view.stopLoading() else view.reload()
    }

    fun goForward() { currentId?.let { engine.peek(it)?.takeIf { v -> v.canGoForward() }?.goForward() } }

    /** Returns false when the browser should be left. */
    fun onBack(): Boolean {
        if (_fullscreen.value != null) { onHideFullscreen(); return true }
        if (_sheet.value != BrowserSheet.None) { dismissSheet(); return true }
        if (_find.value != null) { closeFind(); return true }
        val id = currentId ?: return false
        val view = engine.peek(id)
        val page = _pages.value[id]
        if (view != null && page?.isStartPage != true && view.canGoBack()) { view.goBack(); return true }
        // The start page was opened over a page that is still loaded underneath: go back to it.
        val underneath = view?.url
        if (page?.isStartPage == true && underneath != null && underneath.startsWith("http")) {
            _pages.update { it + (id to page.copy(url = underneath, title = view.title.orEmpty())) }
            _tabs.update { s -> s.update(id) { it.copy(url = underneath) } }
            return true
        }
        return when (settings.value.backAction) {
            BackAction.DoNothing -> true
            BackAction.LeaveBrowser -> false
            BackAction.CloseTabThenBrowser -> {
                if (_tabs.value.tabs.size > 1) { closeTab(id); true } else false
            }
        }
    }

    fun toggleDesktopMode() {
        val tab = currentTab ?: return
        val updated = tab.copy(desktopMode = !tab.desktopMode)
        _tabs.update { s -> s.update(tab.id) { updated } }
        engine.updateTab(updated)
    }

    fun switchIncognito() {
        val target = !(currentTab?.incognito ?: false)
        val existing = _tabs.value.tabs.lastOrNull { it.incognito == target }
        if (existing != null) selectTab(existing.id) else newTab(incognito = target)
    }

    // endregion

    // region Menu actions

    fun toggleBookmark() {
        val tab = currentTab ?: return
        val page = _pages.value[tab.id] ?: return
        if (page.isStartPage) return
        val was = library.value.isBookmarked(page.url)
        libraryStore.updateLibrary { it.toggleBookmark(page.url, page.title, System.currentTimeMillis()) }
        emit(BrowserEvent.Message(if (was) "Bookmark removed" else "Bookmarked"))
    }

    fun addShortcut() {
        val page = currentPage() ?: return
        if (page.isStartPage) return
        libraryStore.updateLibrary { it.addShortcut(page.url, page.title) }
        emit(BrowserEvent.Message("Added to start page"))
    }

    fun removeShortcut(url: String) = libraryStore.updateLibrary { it.removeShortcut(url) }
    fun removeHistory(url: String) = libraryStore.updateLibrary { it.removeHistory(url) }
    fun removeBookmark(url: String) = libraryStore.updateLibrary { it.copy(bookmarks = it.bookmarks.filterNot { b -> b.url == url }) }

    fun toggleSiteAdBlock() {
        val host = UrlResolver.hostOf(currentPage()?.url) ?: return
        val on = host in settings.value.adBlockWhitelist
        settingsStore.update { it.copy(adBlockWhitelist = if (on) it.adBlockWhitelist - host else it.adBlockWhitelist + host) }
        engine.peek(currentId ?: return)?.reload()
        emit(BrowserEvent.Message(if (on) "Ad blocking on for $host" else "Ad blocking off for $host"))
    }

    fun updateSettings(change: (BrowserSettings) -> BrowserSettings) = settingsStore.update(change)

    fun setJavaScript(on: Boolean) { settingsStore.update { it.copy(javaScript = on) }; currentId?.let { engine.peek(it)?.reload() } }

    fun copyLink() { currentPage()?.takeUnless { it.isStartPage }?.let { emit(BrowserEvent.Copy(it.url)); emit(BrowserEvent.Message("Link copied")) } }

    fun copyAllTabLinks() {
        val links = _tabs.value.tabs.mapNotNull { t -> _pages.value[t.id]?.url?.takeUnless(UrlResolver::isInternal) }
        if (links.isEmpty()) return
        emit(BrowserEvent.Copy(links.joinToString("\n")))
        emit(BrowserEvent.Message("${links.size} links copied"))
    }

    fun share(url: String? = currentPage()?.url, title: String? = currentPage()?.title) {
        if (url == null || UrlResolver.isInternal(url)) return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url).putExtra(Intent.EXTRA_SUBJECT, title.orEmpty())
        emit(BrowserEvent.Launch(Intent.createChooser(send, "Share link")))
    }

    fun openInOtherApp() {
        val url = currentPage()?.url?.takeUnless(UrlResolver::isInternal) ?: return
        emit(BrowserEvent.Launch(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Open with")))
    }

    fun translatePage() {
        val url = currentPage()?.url?.takeUnless(UrlResolver::isInternal) ?: return
        newTab("https://translate.google.com/translate?sl=auto&tl=en&u=" + Uri.encode(url), afterCurrent = true)
    }

    fun viewSource() {
        val url = currentPage()?.url?.takeUnless(UrlResolver::isInternal) ?: return
        newTab("view-source:$url".let { if (it.length > 2000) url else it }, afterCurrent = true)
    }

    fun cloneTab() {
        val page = currentPage() ?: return
        newTab(page.url, afterCurrent = true)
    }

    fun printPage(launch: (android.webkit.WebView) -> Unit) { currentId?.let { engine.peek(it) }?.let(launch) }

    fun clearBrowsingData(history: Boolean, cookies: Boolean, cache: Boolean, storage: Boolean) {
        if (history) libraryStore.updateLibrary { it.clearHistory() }
        if (cookies) engine.clearCookies()
        if (cache) engine.clearCache()
        if (storage) engine.clearWebStorage()
        dismissSheet()
        emit(BrowserEvent.Message("Browsing data cleared"))
    }

    fun exitBrowser(rememberTabs: Boolean) {
        if (!rememberTabs) {
            closeAllTabs(null)
        }
        engine.clearOnExit()
        if (settings.value.clearHistoryOnExit) libraryStore.updateLibrary { it.clearHistory() }
        emit(BrowserEvent.Exit)
    }

    // endregion

    // region Find in page

    fun openFind() { _find.value = FindState(); dismissSheet() }
    fun find(query: String) {
        _find.value = (_find.value ?: FindState()).copy(query = query)
        val view = currentId?.let(engine::peek) ?: return
        if (query.isBlank()) view.clearMatches() else view.findAllAsync(query)
    }
    fun findNext(forward: Boolean) { currentId?.let(engine::peek)?.findNext(forward) }
    fun closeFind() { currentId?.let(engine::peek)?.clearMatches(); _find.value = null }

    // endregion

    // region Captured media & downloads

    fun setCaptureFilter(filter: CaptureFilter) { _captureFilter.value = filter }

    fun removeCapture(url: String) { val id = currentId ?: return; _captures.update { it + (id to (it[id] ?: CaptureList()).remove(url)) } }
    fun clearCaptures() { val id = currentId ?: return; _captures.update { it - id } }

    /** Looks up size and type for captured items that do not have them yet. */
    fun probeCaptures() {
        val id = currentId ?: return
        (_captures.value[id]?.items ?: return).forEach { probeMedia(id, it) }
    }

    /**
     * Asks the server for a caught file's size, type and name as soon as it is caught (like 1DM+), so the list
     * already shows sizes when it is opened. Streams are skipped: their playlist's size says nothing about the video.
     */
    private fun probeMedia(tabId: String, media: CapturedMedia) {
        if (media.sizeBytes != null || media.kind == MediaKind.Stream || !media.url.startsWith("http") || !probed.add(media.url)) return
        val tab = tabsById(tabId) ?: return
        val ua = engine.peek(tabId)?.settings?.userAgentString
        viewModelScope.launch {
            probeLimit.withPermit {
                val info = MediaProbe.probe(media.url, ua, media.pageUrl, engine.cookieFor(media.url, tab.incognito)) ?: return@withPermit
                _captures.update { map ->
                    val list = map[tabId] ?: return@update map
                    val serverName = info.contentDisposition?.let(MediaSniffer::parseContentDisposition)?.let(MediaSniffer::sanitize)?.takeUnless(MediaSniffer::isMeaninglessName)
                    map + (tabId to CaptureList(list.items.map {
                        if (it.url != media.url) it else {
                            val mime = it.mime ?: info.mime
                            it.copy(sizeBytes = info.size ?: it.sizeBytes, mime = mime, fileName = MediaSniffer.withRealExtension(serverName ?: it.fileName, mime, it.kind))
                        }
                    }))
                }
            }
        }
    }

    private fun tabsById(id: String) = _tabs.value.tabs.firstOrNull { it.id == id }

    private val _probes = MutableStateFlow<Map<String, com.kaivoflow.feature.browser.engine.MediaProbe.Full?>>(emptyMap())
    /** Size and resume support for drafts in the download editor (null while checking). */
    val probes: StateFlow<Map<String, com.kaivoflow.feature.browser.engine.MediaProbe.Full?>> = _probes.asStateFlow()

    /** Looks up size, real name and resume support while the person reads the editor. */
    private fun probeDraft(draft: DownloadDraft) {
        if (!draft.url.startsWith("http") || _probes.value.containsKey(draft.url)) return
        val incognito = currentTab?.incognito == true
        viewModelScope.launch {
            val info = com.kaivoflow.feature.browser.engine.MediaProbe.probeFull(draft.url, draft.userAgent, draft.referer, engine.cookieFor(draft.url, incognito))
            _probes.update { it + (draft.url to info) }
            val sheet = _sheet.value as? BrowserSheet.Download ?: return@launch
            if (sheet.draft.url != draft.url || info == null) return@launch
            val serverName = info.contentDisposition?.let(MediaSniffer::parseContentDisposition)?.let(MediaSniffer::sanitize)
            val better = sheet.draft.copy(
                sizeBytes = sheet.draft.sizeBytes ?: info.size,
                mime = sheet.draft.mime ?: info.mime,
                urlName = serverName?.takeUnless(MediaSniffer::isMeaninglessName) ?: sheet.draft.urlName,
            )
            _sheet.value = BrowserSheet.Download(better)
        }
    }

    /** The draft with both name choices filled in; the page title wins for videos and music (setting) or hash-like names. */
    private fun named(draft: DownloadDraft, pageTitle: String?, contentDisposition: String? = null): DownloadDraft {
        val urlName = MediaSniffer.fileName(draft.url, contentDisposition, draft.mime, null, preferTitle = false)
        val titleName = pageTitle?.takeIf { it.isNotBlank() && !it.startsWith("http") }?.let { MediaSniffer.fileName(draft.url, null, draft.mime, it, preferTitle = true) }
        val media = draft.kind == MediaKind.Video || draft.kind == MediaKind.Audio || draft.kind == MediaKind.Stream
        val useTitle = titleName != null && ((settings.value.useWebpageTitleAsFileName && media) || MediaSniffer.isMeaninglessName(urlName))
        return draft.copy(fileName = if (useTitle) titleName!! else urlName, titleName = titleName, urlName = urlName)
    }

    private fun showEditor(draft: DownloadDraft) {
        if (settings.value.skipDownloadEditor) { startDownload(draft); return }
        _sheet.value = BrowserSheet.Download(draft)
        probeDraft(draft)
    }

    fun requestDownload(media: CapturedMedia) {
        val tab = currentTab
        val draft = DownloadDraft(
            url = media.url,
            fileName = media.fileName,
            kind = media.kind,
            mime = media.mime,
            sizeBytes = media.sizeBytes,
            referer = media.pageUrl ?: currentPage()?.url,
            userAgent = tab?.let { engine.peek(it.id)?.settings?.userAgentString },
        )
        showEditor(named(draft, media.pageTitle ?: currentPage()?.title))
    }

    fun requestDownloadOfLink(url: String, isImage: Boolean) {
        val page = currentPage()
        val kind = MediaSniffer.kindOf(url) ?: if (isImage) MediaKind.Image else MediaKind.Other
        requestDownload(
            CapturedMedia(url = url, kind = kind, fileName = MediaSniffer.fileName(url, pageTitle = null), pageUrl = page?.url, pageTitle = page?.title)
        )
    }

    fun startDownload(draft: DownloadDraft) {
        val s = settings.value
        dismissSheet()
        if (draft.isBlob) {
            val tabId = draft.tabId ?: currentId ?: return
            pendingBlobName = draft.fileName
            engine.fetchBlob(tabId, draft.url, draft.fileName)
            emit(BrowserEvent.Message("Saving ${draft.fileName}…"))
            return
        }
        if (!draft.url.startsWith("http")) { emit(BrowserEvent.Message("This link can't be downloaded")); return }
        // Download progress lives in notifications; Android 13+ needs the person's OK to show them.
        if (android.os.Build.VERSION.SDK_INT >= 33) emit(BrowserEvent.RuntimePermissions(listOf(android.Manifest.permission.POST_NOTIFICATIONS)) {})
        val incognito = currentTab?.incognito == true
        val job = DownloadJob(
            url = draft.url,
            fileName = draft.fileName,
            kind = draft.kind,
            userAgent = draft.userAgent ?: UserAgents.cleanWebViewUa(""),
            referer = draft.referer,
            cookies = if (incognito) null else engine.cookieFor(draft.url),
            mime = draft.mime,
        )
        if (s.useBuiltInDownloader && !draft.duplicateResolved) {
            // Same link or same file name already in the list: ask, like a download manager does.
            val existing = downloadEngine.tasks.value.firstOrNull { it.url == draft.url || it.fileName.equals(draft.fileName, true) }
            if (existing != null) { _sheet.value = BrowserSheet.Duplicate(draft, existing.id, existing.fileName); return }
        }
        if (s.useBuiltInDownloader) {
            downloadEngine.enqueue(
                com.kaivoflow.feature.browser.download.NewDownload(
                    url = job.url, fileName = job.fileName, kind = job.kind, mime = job.mime, referer = job.referer,
                    userAgent = job.userAgent, cookies = job.cookies, pageUrl = currentPage()?.url,
                    isStream = draft.kind == MediaKind.Stream, sizeHint = draft.sizeBytes,
                    scheduledAt = draft.scheduledAt, wifiOnly = draft.wifiOnly, expectedChecksum = draft.checksum, startPaused = draft.startPaused,
                    maxParts = draft.parts ?: com.kaivoflow.core.browser.SiteRules.effective(s, UrlResolver.hostOf(draft.url)).maxParts,
                )
            )
            emit(BrowserEvent.Message(when {
                draft.startPaused -> "Added to downloads: ${draft.fileName}"
                draft.scheduledAt > System.currentTimeMillis() -> "Scheduled ${draft.fileName}"
                else -> "Downloading ${draft.fileName}"
            }, "Show") { openSheet(BrowserSheet.Downloads) })
            _downloadPulse.update { it + 1 }
            return
        }
        downloads.start(job, s)
            .onSuccess { emit(BrowserEvent.Message("Downloading ${draft.fileName}")) }
            .onFailure { emit(BrowserEvent.Message("Couldn't start the download: ${it.message ?: "unknown error"}")) }
    }

    fun resolveDuplicate(choice: DuplicateChoice?) {
        val d = _sheet.value as? BrowserSheet.Duplicate ?: return
        _sheet.value = BrowserSheet.None
        val draft = d.draft.copy(duplicateResolved = true)
        when (choice) {
            null -> showEditor(d.draft) // Rename: back to the editor
            DuplicateChoice.Cancel -> Unit
            DuplicateChoice.Numbered -> startDownload(draft)
            DuplicateChoice.Overwrite -> { downloadEngine.deleteFileOnly(d.existingId); startDownload(draft.copy(fileName = d.existingName)) }
            DuplicateChoice.OverwriteRemove -> { downloadEngine.remove(d.existingId, deleteFile = true); startDownload(draft.copy(fileName = d.existingName)) }
            DuplicateChoice.UpdateLink -> {
                downloadEngine.updateLink(d.existingId, draft.url, if (currentTab?.incognito == true) null else engine.cookieFor(draft.url), draft.referer, draft.userAgent)
                emit(BrowserEvent.Message("Link updated — continuing ${d.existingName}", "Show") { openSheet(BrowserSheet.Downloads) })
            }
        }
    }

    private val _downloadPulse = MutableStateFlow(0)
    val downloadPulse: StateFlow<Int> = _downloadPulse.asStateFlow()

    /** Downloads every selected captured file in one go. */
    fun downloadMany(items: List<CapturedMedia>) {
        dismissSheet()
        items.forEach { m ->
            startDownload(DownloadDraft(m.url, m.fileName, m.kind, m.mime, m.sizeBytes, m.pageUrl ?: currentPage()?.url, currentTab?.let { engine.peek(it.id)?.settings?.userAgentString }))
        }
    }

    fun setCaptureSort(sort: com.kaivoflow.core.browser.CaptureSort) = settingsStore.update { it.copy(captureSort = sort) }

    fun downloadFolderFor(kind: MediaKind): String = downloads.displayFolder(settings.value, kind)

    private var pendingBlobName: String? = null

    // endregion

    // region Sheets

    fun openSheet(sheet: BrowserSheet) {
        if (sheet == BrowserSheet.Tabs) captureThumb()
        _sheet.value = sheet
        if (sheet == BrowserSheet.Captured) probeCaptures()
    }

    fun dismissSheet() {
        when (val s = _sheet.value) {
            is BrowserSheet.Ssl -> s.handler.cancel()
            is BrowserSheet.SitePermissionAsk -> s.onAnswer(false)
            is BrowserSheet.PermissionAsk -> s.onAnswer(false, false)
            else -> Unit
        }
        _sheet.value = BrowserSheet.None
    }

    fun answerSsl(proceed: Boolean) {
        val s = _sheet.value as? BrowserSheet.Ssl ?: return
        _sheet.value = BrowserSheet.None
        if (proceed) s.handler.proceed() else s.handler.cancel()
    }

    fun answerPermissionAsk(allow: Boolean, remember: Boolean) {
        val s = _sheet.value as? BrowserSheet.PermissionAsk ?: return
        _sheet.value = BrowserSheet.None
        s.onAnswer(allow, remember)
    }

    fun answerPermission(allow: Boolean) {
        val s = _sheet.value as? BrowserSheet.SitePermissionAsk ?: return
        _sheet.value = BrowserSheet.None
        s.onAnswer(allow)
    }

    fun answerExternal(open: Boolean) {
        val s = _sheet.value as? BrowserSheet.ExternalApp ?: return
        _sheet.value = BrowserSheet.None
        if (open) launchExternal(s.url)
    }

    fun deliverFileChooserResult(uris: Array<Uri>?) {
        pendingFileCallback?.onReceiveValue(uris)
        pendingFileCallback = null
    }

    // endregion

    // region EngineListener

    override fun onPageStarted(tabId: String, url: String) {
        recordNavigation(tabId, url)
        if (_loginChip.value?.tabId == tabId) _loginChip.value = null
        val sameDocument = _pages.value[tabId]?.url?.substringBefore('#') == url.substringBefore('#')
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).let { p -> p.copy(url = url, loading = true, progress = 10, favicon = if (sameDocument) p.favicon else null, blocked = 0, title = if (sameDocument) p.title else "") }) }
        _tabs.update { s -> s.update(tabId) { it.copy(url = url, title = if (sameDocument) it.title else "") } }
        _captures.update { it - tabId }
    }

    override fun onPageFinished(tabId: String, url: String, title: String?) {
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).copy(url = url, loading = false, progress = 100, title = title?.takeIf { t -> t.isNotBlank() && !t.startsWith("http") } ?: it[tabId]?.title.orEmpty())) }
        val tab = _tabs.value.tabs.firstOrNull { it.id == tabId } ?: return
        // A fresh picture for the tab switcher once the page has drawn (a picture taken mid-load is blank).
        if (tabId == currentId) viewModelScope.launch { kotlinx.coroutines.delay(700); if (tabId == currentId) captureThumb(tabId) }
        if (!tab.incognito) libraryStore.updateLibrary { it.visit(url, title.orEmpty(), System.currentTimeMillis()) }
        // The page's own "sign-in form here" report can arrive before onPageStarted on fast pages; check again now.
        val host = UrlResolver.hostOf(url)
        if (!tab.incognito && settings.value.autofillPasswords && host != null && _loginChip.value?.tabId != tabId && passwords.forHost(host).isNotEmpty()) {
            engine.evaluate(tabId, "!!document.querySelector('input[type=password]')") { r -> if (r == "true") onLoginForm(tabId, host) }
        }
    }

    override fun onProgress(tabId: String, progress: Int) {
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).copy(progress = progress, loading = progress < 100)) }
    }

    override fun onTitle(tabId: String, title: String) {
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).copy(title = title)) }
        _tabs.update { s -> s.update(tabId) { it.copy(title = title) } }
        val tab = _tabs.value.tabs.firstOrNull { it.id == tabId }
        val url = _pages.value[tabId]?.url
        if (tab?.incognito == false && url != null) libraryStore.updateLibrary { it.retitle(url, title) }
    }

    override fun onFavicon(tabId: String, icon: Bitmap) {
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).copy(favicon = icon)) }
    }

    override fun onUrlChanged(tabId: String, url: String, canGoBack: Boolean, canGoForward: Boolean) {
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).copy(url = url, canGoBack = canGoBack, canGoForward = canGoForward)) }
        _tabs.update { s -> s.update(tabId) { it.copy(url = url) } }
    }

    override fun onMediaFound(tabId: String, url: String, mime: String?, pageTitle: String?) {
        val s = settings.value
        if (!s.captureMedia) return
        val kind = MediaSniffer.shouldCapture(url, mime, s.captureKinds, com.kaivoflow.core.browser.CustomExtensions.parse(s.customCaptureExtensions)) ?: return
        onMediaFoundKind(tabId, url, mime, kind, pageTitle)
    }

    private fun onMediaFoundKind(tabId: String, url: String, mime: String?, kind: MediaKind, pageTitle: String? = null) {
        val s = settings.value
        val page = _pages.value[tabId]
        val title = pageTitle?.takeIf { it.isNotBlank() } ?: page?.title
        val media = CapturedMedia(
            url = url,
            kind = kind,
            fileName = MediaSniffer.withRealExtension(
                MediaSniffer.fileName(url, mime = mime?.takeUnless { it.endsWith("/*") }, pageTitle = title, preferTitle = s.useWebpageTitleAsFileName && (kind == MediaKind.Video || kind == MediaKind.Audio || kind == MediaKind.Stream)),
                mime?.takeUnless { it.endsWith("/*") }, kind,
            ),
            mime = mime?.takeUnless { it.endsWith("/*") },
            pageUrl = page?.url,
            pageTitle = title,
            capturedAt = System.currentTimeMillis(),
        )
        val before = _captures.value[tabId]?.count ?: 0
        _captures.update { it + (tabId to (it[tabId] ?: CaptureList()).add(media)) }
        if ((_captures.value[tabId]?.count ?: 0) > before) {
            if (tabId == currentId) _capturePulse.update { it + 1 }
            _captures.value[tabId]?.items?.firstOrNull { it.url == url }?.let { probeMedia(tabId, it) }
        }
    }

    override fun onBlocked(tabId: String) {
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).let { p -> p.copy(blocked = p.blocked + 1) }) }
    }

    override fun onDownloadRequested(tabId: String, request: DownloadRequest) {
        val isBlob = request.url.startsWith("blob:")
        val name = MediaSniffer.fileName(request.url, request.contentDisposition, request.mime, request.pageTitle)
        val draft = DownloadDraft(
            url = request.url,
            fileName = name,
            kind = MediaSniffer.kindOf(name, request.mime) ?: MediaKind.Other,
            mime = request.mime,
            sizeBytes = request.contentLength.takeIf { it > 0 },
            referer = request.pageUrl,
            userAgent = request.userAgent,
            isBlob = isBlob,
            tabId = tabId,
        )
        // A download opened in a new tab has no title of its own: use the page it came from.
        val title = request.pageTitle?.takeIf { it.isNotBlank() && !it.startsWith("http") && it != "about:blank" }
            ?: popupOpener[tabId]?.let { _pages.value[it]?.title }
            ?: _pages.value[tabId]?.title
        showEditor(if (isBlob) draft else named(draft, title, request.contentDisposition))
        // A download opened in a fresh blank tab leaves an empty tab behind; close it. A tab that was pointed
        // straight at the file goes back to where it was (or its start page), so it does not re-download on restore.
        val page = _pages.value[tabId]
        val view = engine.peek(tabId)
        if (page != null && (page.url == request.url || page.url == "about:blank")) {
            when {
                view?.canGoBack() == true -> view.goBack()
                _tabs.value.tabs.size > 1 && page.url == "about:blank" -> closeTab(tabId)
                else -> openIn(tabId, BrowserSettings.HOMEPAGE_START)
            }
        }
    }

    override fun onBlob(dataUrl: String, mime: String, fileName: String) {
        val name = fileName.ifBlank { pendingBlobName.orEmpty() }
        pendingBlobName = null
        viewModelScope.launch {
            downloads.saveDataUrl(dataUrl, name, mime, settings.value)
                .onSuccess { emit(BrowserEvent.Message("Saved to $it")) }
                .onFailure { emit(BrowserEvent.Message("Couldn't save: ${it.message}")) }
        }
    }

    override fun onNewWindow(tabId: String, userGesture: Boolean): String? {
        val policy = com.kaivoflow.core.browser.SiteRules.effective(settings.value, UrlResolver.hostOf(_pages.value[tabId]?.url)).popups
        if (policy == PopupPolicy.Block && !userGesture) {
            emit(BrowserEvent.Message("Pop-up blocked"))
            return null
        }
        val opener = _tabs.value.tabs.firstOrNull { it.id == tabId }
        val background = policy == PopupPolicy.Ask && !userGesture
        val id = newTab(url = "about:blank", incognito = opener?.incognito ?: false, select = !background, afterCurrent = true)
        popupOpener[id] = tabId
        // Its first address is checked against the pop-up rules before anything shows.
        engine.markPopup(id, UrlResolver.hostOf(_pages.value[tabId]?.url))
        opener?.groupId?.let { gid -> _tabs.update { it.addToGroup(id, gid) } }
        if (background) emit(BrowserEvent.Message("A page opened a new tab", "Show") { selectTab(id) })
        return id
    }

    override fun onAdNavigationBlocked(tabId: String, url: String, popup: Boolean) {
        onBlocked(tabId)
        if (popup && _tabs.value.tabs.size > 1) {
            val wasSelected = currentId == tabId
            _tabs.update { it.close(tabId).copy(recentlyClosed = it.recentlyClosed) }
            engine.destroy(tabId)
            _pages.update { it - tabId }
            if (wasSelected) _tabs.value.selected?.let { selectTab(it.id) }
        }
        emit(BrowserEvent.Message(if (popup) "Ad pop-up blocked" else "Ad redirect blocked", "Open anyway") {
            newTab(url, afterCurrent = true)
        })
    }

    override fun onCloseWindow(tabId: String) { if (_tabs.value.tabs.size > 1) closeTab(tabId) }

    override fun onLongPress(tabId: String, hit: HitInfo) {
        // While the RPA studio records this tab, holding an element opens the recorder's element menu: the browser's
        // own image/link menu would cover it.
        if (_rpaRecording.value?.tabId == tabId) { rpaRequest?.holdScript?.let { engine.evaluate(tabId, it) }; return }
        _sheet.value = BrowserSheet.LongPress(hit)
    }

    override fun onShowFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) { _fullscreen.value = view to callback }

    override fun onHideFullscreen() {
        val current = _fullscreen.value ?: return
        _fullscreen.value = null
        runCatching { current.second.onCustomViewHidden() }
    }

    override fun onPermissionRequest(tabId: String, request: PermissionRequest) {
        val site = com.kaivoflow.core.browser.SiteRules.effective(settings.value, request.origin.host?.removePrefix("www."))
        val s = settings.value.copy(cameraPermission = site.camera, microphonePermission = site.microphone)
        val wanted = request.resources.toList()
        val label = wanted.joinToString(" and ") {
            when (it) { PermissionRequest.RESOURCE_VIDEO_CAPTURE -> "camera"; PermissionRequest.RESOURCE_AUDIO_CAPTURE -> "microphone"; PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> "protected media"; else -> "device access" }
        }
        val policies = wanted.map {
            when (it) { PermissionRequest.RESOURCE_VIDEO_CAPTURE -> s.cameraPermission; PermissionRequest.RESOURCE_AUDIO_CAPTURE -> s.microphonePermission; else -> SitePermission.Ask }
        }
        if (policies.any { it == SitePermission.Block }) { request.deny(); return }
        val android = wanted.mapNotNull {
            when (it) { PermissionRequest.RESOURCE_VIDEO_CAPTURE -> android.Manifest.permission.CAMERA; PermissionRequest.RESOURCE_AUDIO_CAPTURE -> android.Manifest.permission.RECORD_AUDIO; else -> null }
        }
        val grant = {
            if (android.isEmpty()) request.grant(request.resources)
            else emit(BrowserEvent.RuntimePermissions(android) { ok -> if (ok) request.grant(request.resources) else request.deny() })
        }
        if (policies.all { it == SitePermission.Allow }) grant()
        else {
            val host = request.origin.host?.removePrefix("www.") ?: request.origin.toString()
            _sheet.value = BrowserSheet.PermissionAsk(host, label) { allow, remember ->
                if (remember) {
                    val choice = if (allow) SitePermission.Allow else SitePermission.Block
                    updateSiteRule(host, reload = false) { r ->
                        var n = r
                        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in wanted) n = n.copy(camera = choice)
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in wanted) n = n.copy(microphone = choice)
                        n
                    }
                }
                if (allow) grant() else request.deny()
            }
        }
    }

    override fun onGeolocationRequest(tabId: String, origin: String, callback: GeolocationPermissions.Callback) {
        val answer: (Boolean) -> Unit = { allow ->
            if (!allow) callback.invoke(origin, false, false)
            else emit(BrowserEvent.RuntimePermissions(listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)) { ok -> callback.invoke(origin, ok, false) })
        }
        val host = UrlResolver.hostOf(origin) ?: origin
        when (com.kaivoflow.core.browser.SiteRules.effective(settings.value, host).location) {
            SitePermission.Block -> callback.invoke(origin, false, false)
            SitePermission.Allow -> answer(true)
            SitePermission.Ask -> _sheet.value = BrowserSheet.PermissionAsk(host, "location") { allow, remember ->
                if (remember) updateSiteRule(host, reload = false) { it.copy(location = if (allow) SitePermission.Allow else SitePermission.Block) }
                answer(allow)
            }
        }
    }

    override fun onFileChooser(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = callback
        val intent = runCatching { params.createIntent() }.getOrNull() ?: Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
        if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        emit(BrowserEvent.FileChooser(intent))
        return true
    }

    override fun onExternalLink(tabId: String, url: String) {
        when (com.kaivoflow.core.browser.SiteRules.effective(settings.value, UrlResolver.hostOf(_pages.value[tabId]?.url)).externalApps) {
            SitePermission.Allow -> launchExternal(url)
            SitePermission.Block -> fallbackFromIntent(tabId, url)
            SitePermission.Ask -> _sheet.value = BrowserSheet.ExternalApp(url)
        }
    }

    override fun onSslError(tabId: String, handler: SslErrorHandler, error: SslError) {
        _sheet.value = BrowserSheet.Ssl(handler, error)
    }

    override fun onFindResult(activeIndex: Int, total: Int, done: Boolean) {
        _find.update { it?.copy(active = if (total == 0) 0 else activeIndex + 1, total = total) }
    }

    override fun onRendererGone(tabId: String) {
        emit(BrowserEvent.Message("This page stopped working and was closed", "Reload") {
            _tabs.value.tabs.firstOrNull { it.id == tabId }?.let { engine.obtain(it) }
        })
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).copy(loading = false, progress = 100)) }
    }

    // endregion

    private fun launchExternal(url: String) {
        val intent = if (url.startsWith("intent:")) runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) }.getOrNull()
        else Intent(Intent.ACTION_VIEW, Uri.parse(url))
        if (intent == null) return
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        emit(BrowserEvent.Launch(intent))
        // If no app can open it, an intent may carry a web fallback.
        intent.getStringExtra("browser_fallback_url")?.takeIf { it.startsWith("http") }?.let { fallback -> currentId?.let { openIn(it, fallback) } }
    }

    private fun fallbackFromIntent(tabId: String, url: String) {
        if (!url.startsWith("intent:")) { emit(BrowserEvent.Message("Opening other apps is turned off")); return }
        val fallback = runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") }.getOrNull()
        if (fallback != null && fallback.startsWith("http")) openIn(tabId, fallback)
    }

    // region Tab groups

    fun groupTabs(tabIds: List<String>, name: String = "") {
        _tabs.update { it.createGroup(UUID.randomUUID().toString(), tabIds, name) }
    }

    fun addTabToGroup(tabId: String, groupId: String) = _tabs.update { it.addToGroup(tabId, groupId) }
    fun removeTabFromGroup(tabId: String) = _tabs.update { it.removeFromGroup(tabId) }
    fun renameGroup(groupId: String, name: String) = _tabs.update { it.renameGroup(groupId, name) }
    fun recolorGroup(groupId: String, color: com.kaivoflow.core.browser.TabGroupColor) = _tabs.update { it.recolorGroup(groupId, color) }
    fun ungroup(groupId: String) = _tabs.update { it.ungroup(groupId) }

    fun closeGroup(groupId: String) {
        val (next, closed) = _tabs.value.closeGroup(groupId)
        _tabs.value = next
        closed.forEach { engine.destroy(it) }
        _pages.update { it - closed.toSet() }
        _captures.update { it - closed.toSet() }
        if (_tabs.value.tabs.isEmpty()) newTab(incognito = false)
    }

    fun newTabInGroup(groupId: String) {
        val g = _tabs.value.group(groupId) ?: return
        val id = newTab(incognito = g.incognito)
        _tabs.update { it.addToGroup(id, groupId) }
    }

    /** Opens [url] in a new tab inside [groupId], or a new group when null. */
    fun openInGroup(url: String, groupId: String?) {
        dismissSheet()
        val id = newTab(url, select = false, afterCurrent = true)
        if (groupId != null) _tabs.update { it.addToGroup(id, groupId) }
        else {
            val current = currentId
            groupTabs(listOfNotNull(current, id))
        }
        emit(BrowserEvent.Message("Opened in tab group", "Show") { selectTab(id) })
    }

    // endregion

    // region Long press & page tools

    fun runLongPress(item: com.kaivoflow.core.browser.LongPressItem, hit: HitInfo) {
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

    fun saveLongPressMenu(order: List<com.kaivoflow.core.browser.LongPressItem>, hidden: Set<com.kaivoflow.core.browser.LongPressItem>) {
        settingsStore.update { it.copy(longPressOrder = order.map { i -> i.name }, longPressHidden = hidden.map { i -> i.name }.toSet()) }
    }

    fun resetLongPressMenu() = settingsStore.update { it.copy(longPressOrder = emptyList(), longPressHidden = emptySet()) }

    /** Hides the element now and remembers it for the site (as a cosmetic rule). */
    fun hideElement(hit: HitInfo, selector: String?) {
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
    fun toggleMask() {
        val id = currentId ?: return
        val on = !engine.isMaskOn(id)
        if (on && !settings.value.mediaMask) settingsStore.update { it.copy(mediaMask = true) }
        engine.setMaskForTab(id, on)
        _maskTick.update { it + 1 }
        emit(BrowserEvent.Message(if (on) "Media mask on" else "Media mask off for this tab"))
    }

    fun toggleMaskForSite() {
        val host = UrlResolver.hostOf(currentPage()?.url) ?: return
        val excepted = com.kaivoflow.core.browser.AdBlocker.isListed(host, settings.value.maskExceptions)
        settingsStore.update { it.copy(maskExceptions = if (excepted) it.maskExceptions - host else it.maskExceptions + host) }
        currentId?.let { engine.setMaskForTab(it, excepted) }
        _maskTick.update { it + 1 }
        emit(BrowserEvent.Message(if (excepted) "Media mask on for $host" else "Media never masked on $host"))
    }

    private val _maskTick = MutableStateFlow(0)
    val maskTick: StateFlow<Int> = _maskTick.asStateFlow()
    fun isMaskOn(): Boolean = currentId?.let(engine::isMaskOn) ?: false

    /** Collects every file link on the page into the captured list. */
    fun grabPageFiles() {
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

    fun openReader() {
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

    fun readAloud() {
        val id = currentId ?: return
        dismissSheet()
        engine.evaluate(id, com.kaivoflow.feature.browser.engine.PageScripts.PAGE_TEXT) { raw ->
            val text = runCatching { org.json.JSONTokener(raw ?: "\"\"").nextValue() as String }.getOrNull().orEmpty()
            if (text.isBlank()) emit(BrowserEvent.Message("Nothing to read on this page")) else emit(BrowserEvent.Speak(text))
        }
    }

    fun stopReading() = emit(BrowserEvent.Speak(null))
    fun speakText(text: String) = emit(BrowserEvent.Speak(text))

    /** Fetches each page, finds every file it links to and lists them in Files found. */
    fun grabUrls(urls: List<String>, done: () -> Unit) {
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
    fun savePage(dir: java.io.File) {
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

    fun bookmarkAllTabs() {
        val now = System.currentTimeMillis()
        val pages = _tabs.value.tabs.filterNot { it.incognito }.mapNotNull { t -> _pages.value[t.id]?.takeUnless { it.isStartPage } }
        libraryStore.updateLibrary { lib -> pages.fold(lib) { acc, p -> if (acc.isBookmarked(p.url)) acc else acc.toggleBookmark(p.url, p.title, now) } }
        dismissSheet()
        emit(BrowserEvent.Message("${pages.size} tabs bookmarked"))
    }

    fun openLinksFromClipboard(text: String?) {
        dismissSheet()
        val links = Regex("https?://[^\\s\"'<>]+").findAll(text.orEmpty()).map { it.value.trimEnd('.', ',', ')') }.distinct().take(30).toList()
        if (links.isEmpty()) { emit(BrowserEvent.Message("No links in the clipboard")); return }
        links.forEach { newTab(it, select = false, afterCurrent = true) }
        emit(BrowserEvent.Message("Opened ${links.size} tabs", "Tabs") { openSheet(BrowserSheet.Tabs) })
    }

    fun addToHomeScreen() {
        val page = currentPage()?.takeUnless { it.isStartPage } ?: return
        dismissSheet()
        emit(BrowserEvent.PinShortcut(page.url, page.title.ifBlank { UrlResolver.hostOf(page.url) ?: "Page" }))
    }

    fun videoCommand(js: String, callback: ((String?) -> Unit)? = null) {
        val id = currentId ?: return
        engine.evaluate(id, com.kaivoflow.feature.browser.engine.PageScripts.video(js), callback)
    }

    fun downloadCurrentVideo() {
        videoCommand("") { raw ->
            val src = runCatching { org.json.JSONObject(org.json.JSONTokener(raw ?: "\"{}\"").nextValue() as String).optString("src") }.getOrNull()
            if (src != null && src.startsWith("http")) requestDownloadOfLink(src, false)
            else { onHideFullscreen(); openSheet(BrowserSheet.Captured) }
        }
    }

    private fun saveDataImage(dataUrl: String) {
        viewModelScope.launch {
            val mime = dataUrl.substringAfter("data:").substringBefore(';')
            downloads.saveDataUrl(dataUrl, "image-${System.currentTimeMillis()}." + (MediaSniffer.extensionForMime(mime) ?: "png"), mime, settings.value)
                .onSuccess { emit(BrowserEvent.Message("Saved to $it")) }
        }
    }

    private fun shareImage(url: String) {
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

    /** Set by the screen: where shared files go and how they become content URIs. */
    var shareDir: java.io.File? = null
    var shareProvider: ((java.io.File) -> Uri?)? = null

    // endregion

    // region Site settings

    fun currentHost(): String? = UrlResolver.hostOf(currentPage()?.url)

    fun openSitePanel() { currentHost()?.let { openSheet(BrowserSheet.Site(it)) } }

    /** Changes [host]'s own rule; open tabs on that site pick it up straight away. */
    fun updateSiteRule(host: String, reload: Boolean = true, change: (com.kaivoflow.core.browser.SiteRule) -> com.kaivoflow.core.browser.SiteRule) {
        settingsStore.update { it.copy(siteRules = com.kaivoflow.core.browser.SiteRules.upsert(it.siteRules, host, change)) }
        // The engine sees the new settings on the next frame; re-apply then.
        viewModelScope.launch {
            kotlinx.coroutines.delay(60)
            _tabs.value.tabs.filter { t -> UrlResolver.hostOf(_pages.value[t.id]?.url)?.let { h -> h == host || h.endsWith(".$host") } == true }
                .forEach { engine.refreshSite(it.id, reload && it.id == currentId) }
        }
    }

    fun resetSite(host: String) {
        settingsStore.update { it.copy(siteRules = com.kaivoflow.core.browser.SiteRules.remove(it.siteRules, host), adBlockWhitelist = it.adBlockWhitelist - host, maskExceptions = it.maskExceptions - host) }
        currentId?.let { id -> viewModelScope.launch { kotlinx.coroutines.delay(60); engine.refreshSite(id, true) } }
        emit(BrowserEvent.Message("$host uses your normal settings again"))
    }

    fun setSiteAdBlock(host: String, on: Boolean) {
        settingsStore.update { it.copy(adBlockWhitelist = if (on) it.adBlockWhitelist - host else it.adBlockWhitelist + host) }
        currentId?.let { engine.peek(it)?.reload() }
    }

    fun setSiteMask(host: String, on: Boolean) {
        settingsStore.update { it.copy(maskExceptions = if (on) it.maskExceptions - host else it.maskExceptions + host) }
        currentId?.let { engine.setMaskForTab(it, on) }
        _maskTick.update { it + 1 }
    }

    fun clearSiteCookies(host: String) {
        val n = engine.clearSiteCookies(host, currentTab?.incognito == true)
        emit(BrowserEvent.Message(if (n > 0) "Removed $n cookies for $host — you may be signed out" else "No cookies stored for $host"))
    }

    fun clearSiteData(host: String) {
        clearSiteCookies(host)
        currentId?.let { engine.evaluate(it, "try{localStorage.clear();sessionStorage.clear();indexedDB.databases&&indexedDB.databases().then(function(l){l.forEach(function(d){indexedDB.deleteDatabase(d.name);});});}catch(e){}") }
        currentId?.let { engine.peek(it)?.reload() }
    }

    /** Cookies of the current site as a cookies.txt file (for yt-dlp, curl, another browser). */
    fun exportSiteCookies(host: String) {
        val url = currentPage()?.url ?: "https://$host/"
        val header = engine.cookieFor(url, currentTab?.incognito == true)
        if (header.isNullOrBlank()) { emit(BrowserEvent.Message("No cookies to export for $host")); return }
        val list = com.kaivoflow.core.browser.CookieFile.fromHeader(host, header, System.currentTimeMillis() / 1000)
        emit(BrowserEvent.ShareText(com.kaivoflow.core.browser.CookieFile.toNetscape(list), "cookies-$host.txt", "text/plain"))
    }

    fun importCookies(text: String) {
        val list = com.kaivoflow.core.browser.CookieFile.parse(text)
        if (list.isEmpty()) { emit(BrowserEvent.Message("No cookies found in that file")); return }
        val n = engine.importCookies(list)
        val hosts = com.kaivoflow.core.browser.CookieFile.hosts(list)
        emit(BrowserEvent.Message("Imported $n cookies for ${hosts.size} site(s)", "Reload") { currentId?.let { engine.peek(it)?.reload() } })
    }

    // endregion

    // region Passwords

    override fun onLoginSubmitted(tabId: String, host: String, username: String, password: String) {
        val s = settings.value
        val tab = _tabs.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (!s.savePasswords || tab.incognito) return
        val offer = com.kaivoflow.core.browser.LoginVault.offerFor(passwords.logins.value, host, username, password, s.neverSavePasswordSites) ?: return
        if (_sheet.value == BrowserSheet.None) _sheet.value = BrowserSheet.SavePassword(host, username, password, offer == com.kaivoflow.core.browser.LoginOffer.Update)
    }

    override fun onLoginForm(tabId: String, host: String) {
        if (!settings.value.autofillPasswords) return
        val tab = _tabs.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.incognito) return
        val logins = passwords.forHost(host)
        if (logins.isNotEmpty()) _loginChip.value = LoginChip(tabId, host, logins)
    }

    fun savePassword(host: String, username: String, password: String) {
        passwords.save(host, username, password)
        dismissSheet()
        emit(BrowserEvent.Message("Password saved for $host", "Passwords") { openSheet(BrowserSheet.Passwords) })
    }

    fun neverSaveFor(host: String) {
        settingsStore.update { it.copy(neverSavePasswordSites = it.neverSavePasswordSites + host) }
        dismissSheet()
    }

    fun dismissLoginChip() { _loginChip.value = null }

    /** Asks for the screen lock first when the person wants that, then runs [action]. Unlocked for 5 minutes. */
    fun withUnlock(reason: String, action: () -> Unit) {
        if (!settings.value.lockPasswords || System.currentTimeMillis() < unlockedUntil) { action(); return }
        emit(BrowserEvent.Authenticate(reason) { ok -> if (ok) { unlockedUntil = System.currentTimeMillis() + 5 * 60_000; action() } })
    }

    fun fillLogin(login: com.kaivoflow.core.browser.SavedLogin) {
        val chip = _loginChip.value
        val tabId = chip?.tabId ?: currentId ?: return
        withUnlock("Fill your password for ${login.host}") {
            engine.fillLogin(tabId, login, submit = settings.value.autoSubmitLogin) { r -> if (r?.contains("none") == true) emit(BrowserEvent.Message("No sign-in box found on this page")) }
            passwords.markUsed(login.id)
            _loginChip.value = null
        }
    }

    fun suggestPassword() {
        val id = currentId ?: return
        val pw = com.kaivoflow.core.browser.LoginVault.generate()
        engine.evaluate(id, com.kaivoflow.feature.browser.engine.PrivacyScripts.fillNewPassword(pw)) { r ->
            val n = r?.trim('"')?.toIntOrNull() ?: 0
            if (n == 0) emit(BrowserEvent.Message("No password box on this page"))
            else { emit(BrowserEvent.Copy(pw)); emit(BrowserEvent.Message("Strong password filled and copied — it's saved when you sign up")) }
        }
        dismissSheet()
    }

    // endregion

    // region Video, background play & picture-in-picture

    /** The app went to the background: without background play, the page's media pauses like in other browsers. */
    fun onAppBackground(inPip: Boolean) {
        if (inPip || settings.value.backgroundPlay || com.kaivoflow.feature.browser.floating.FloatingBrowserService.floatingTab.value != null) return
        engine.pauseAllMedia()
    }

    /** Set by the screen: shows or updates the media notification. */
    var mediaNotifier: ((title: String, site: String, playing: Boolean) -> Unit)? = null

    override fun onPlayback(tabId: String, playing: Boolean, title: String) {
        if (!settings.value.backgroundPlay) return
        val tab = _tabs.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (!playing && engine.mediaTab != tabId) return
        engine.mediaTab = tabId
        mediaNotifier?.invoke(title.ifBlank { _pages.value[tabId]?.title.orEmpty() }, if (tab.incognito) "Private tab" else UrlResolver.hostOf(_pages.value[tabId]?.url).orEmpty(), playing)
    }

    fun toggleBackgroundPlay() {
        val on = !settings.value.backgroundPlay
        settingsStore.update { it.copy(backgroundPlay = on) }
        emit(BrowserEvent.Message(if (on) "Background play on: videos and music keep playing when you leave the app" else "Background play off"))
        currentId?.let { id -> viewModelScope.launch { kotlinx.coroutines.delay(100); engine.peek(id)?.reload() } }
    }

    /** Picture-in-picture: the full-screen video, or the page's main video stretched over the page. */
    fun requestPip() {
        dismissSheet()
        val id = currentId ?: return
        engine.mediaTab = id
        engine.evaluate(id, com.kaivoflow.feature.browser.engine.PrivacyScripts.MEDIA_STATE) { raw ->
            val o = parseJson(raw)
            if (o == null || !o.optBoolean("video")) { emit(BrowserEvent.Message("No video on this page")); return@evaluate }
            val ratio = if (o.optInt("w") > 0 && o.optInt("h") > 0) o.optInt("w").toFloat() / o.optInt("h") else 16f / 9
            if (_fullscreen.value == null) {
                engine.evaluate(id, com.kaivoflow.feature.browser.engine.PrivacyScripts.VIDEO_FILL_ON)
                _pipFill.value = true
            }
            emit(BrowserEvent.EnterPip(ratio))
        }
    }

    fun onPipChanged(inPip: Boolean) {
        if (!inPip && _pipFill.value) {
            _pipFill.value = false
            currentId?.let { engine.evaluate(it, com.kaivoflow.feature.browser.engine.PrivacyScripts.VIDEO_FILL_OFF) }
        }
    }

    fun mediaCommand(command: String) { (engine.mediaTab ?: currentId)?.let { engine.evaluate(it, com.kaivoflow.feature.browser.engine.PrivacyScripts.media(command)) } }

    // endregion

    // region Screenshot, QR, backup

    fun screenshot() {
        dismissSheet()
        val id = currentId ?: return
        val bmp = engine.capture(id) ?: run { emit(BrowserEvent.Message("Nothing to capture yet")); return }
        val name = MediaSniffer.sanitize(currentPage()?.title?.ifBlank { null } ?: currentHost() ?: "page").take(60) + "-" + System.currentTimeMillis() + ".png"
        emit(BrowserEvent.SaveImage(bmp, name))
    }

    fun showQr() {
        val page = currentPage()?.takeUnless { it.isStartPage } ?: return
        openSheet(BrowserSheet.Qr(page.url, page.title.ifBlank { currentHost().orEmpty() }))
    }

    fun scanQr() { dismissSheet(); emit(BrowserEvent.ScanQr) }

    fun onQrScanned(text: String?) {
        if (text.isNullOrBlank()) { emit(BrowserEvent.Message("No QR code found — try again closer and steadier")); return }
        if (text.startsWith("http://") || text.startsWith("https://")) newTab(text, afterCurrent = true)
        else openSheet(BrowserSheet.QrResult(text))
    }

    fun searchText(text: String) {
        dismissSheet()
        val tab = currentTab
        val engineChoice = if (tab?.incognito == true) settings.value.incognitoSearchEngine else settings.value.searchEngine
        newTab(UrlResolver.search(text, engineChoice, settings.value.customSearchUrl), afterCurrent = true)
    }

    // endregion

    // region Automation: site scripts & recorder

    /** A recording in progress: the tab it watches and the steps so far. */
    data class RecordingSession(val tabId: String, val startUrl: String, val steps: List<com.kaivoflow.core.browser.RpaStep>, val extractNext: Boolean = false)

    private val _recording = MutableStateFlow<RecordingSession?>(null)
    val recording: StateFlow<RecordingSession?> = _recording.asStateFlow()

    fun scriptsHere(): List<com.kaivoflow.core.browser.SiteScript> = scriptHost.scriptsFor(currentPage()?.url)

    /** Presses the page's scripts' main action (like the extension's toolbar button). */
    fun runScriptAction() {
        val id = currentId ?: return
        dismissSheet()
        scriptHost.runAction(id) { n -> emit(BrowserEvent.Message(if (n > 0) "Script started" else "No script on this page answers that — use its buttons on the page")) }
    }

    fun reloadForScripts() { currentId?.let { engine.peek(it)?.reload() } }

    override fun onScriptToast(tabId: String, text: String) = emit(BrowserEvent.Message(text))

    fun startRecording() {
        val id = currentId ?: return
        val url = currentPage()?.url?.takeIf { it.startsWith("http") } ?: run { emit(BrowserEvent.Message("Open the website to automate first, then start recording")); return }
        dismissSheet()
        scriptHost.recordingTab = id
        _recording.value = RecordingSession(id, url, listOf(com.kaivoflow.core.browser.RpaStep(com.kaivoflow.core.browser.RpaAction.Open, url = url)))
        engine.evaluate(id, com.kaivoflow.feature.browser.scripts.RpaScripts.RECORDER)
        emit(BrowserEvent.Message("Recording: use the page normally. Every tap and text is saved as a step."))
    }

    // region Recording for the RPA studio

    /** A website being recorded for an RPA flow: the tab, and whether only one element is being picked. */
    data class RpaRecording(val tabId: String, val pickOnly: Boolean = false)

    private var rpaRequest: RpaRecordingLink.Request? = null
    private val _rpaRecording = MutableStateFlow<RpaRecording?>(null)
    val rpaRecording: StateFlow<RpaRecording?> = _rpaRecording.asStateFlow()

    /**
     * Opens a page another part of the app linked to: in a new tab, except for the RPA studio's recordings, which
     * reuse the tab of the previous recording while it's still open (ten recordings don't leave ten tabs).
     */
    fun openLinked(url: String) {
        val reuse = (RpaRecordingLink.lastTabId ?: _tabs.value.recordingTabId)?.takeIf { RpaRecordingLink.pending?.url == url }?.let(::tabsById)
        // Only while it's still on that site: a tab the person has since browsed elsewhere in is left alone.
        fun host(u: String) = runCatching { java.net.URI(u).host.orEmpty().removePrefix("www.") }.getOrDefault("")
        if (reuse != null && !reuse.incognito && host(reuse.url) == host(url) && host(url).isNotEmpty()) { selectTab(reuse.id); openIn(reuse.id, url) } else newTab(url)
    }

    /** Starts the RPA studio's recording in the current tab, when it asked for one at [url]. */
    fun claimRpaRecording(url: String) {
        val r = RpaRecordingLink.pending?.takeIf { it.url == url } ?: return
        RpaRecordingLink.pending = null
        val id = currentId ?: return
        RpaRecordingLink.lastTabId = id
        if (_tabs.value.recordingTabId != id) _tabs.update { it.copy(recordingTabId = id) }
        rpaRequest = r
        val script = r.script(RpaRecordingLink.bridge)
        scriptHost.recordingTab = id
        scriptHost.recordingScript = script
        engine.evaluate(id, script)
        _rpaRecording.value = RpaRecording(id, pickOnly = r.pickOnly)
        if (r.pickOnly) engine.evaluate(id, r.pickScript)
        RpaRecordingLink.session = object : RpaRecordingLink.Session {
            override fun run(script: String) { _rpaRecording.value?.let { s -> engine.evaluate(s.tabId, script) } }
            override fun end(save: Boolean) = finishRpaRecording(save)
        }
    }

    /** Ends the RPA recording: [save] true hands the actions to the flow, false throws them away. */
    fun finishRpaRecording(save: Boolean) {
        val s = _rpaRecording.value ?: return
        val r = rpaRequest ?: return
        engine.evaluate(s.tabId, r.stopScript)
        scriptHost.recordingTab = null
        scriptHost.recordingScript = null
        rpaRequest = null
        RpaRecordingLink.session = null
        _rpaRecording.value = null
        r.onEnd(save)
    }

    private fun onRpaStep(json: String) {
        val r = rpaRequest ?: return
        val s = _rpaRecording.value ?: return
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return
        // Where the element is on the phone's screen, so the recorder can picture it.
        o.optJSONArray("rect")?.takeIf { it.length() == 4 }?.let { rect ->
            engine.peek(s.tabId)?.let { v ->
                val at = IntArray(2).also(v::getLocationOnScreen)
                o.put("screen", org.json.JSONArray(listOf(at[0] + rect.optInt(0), at[1] + rect.optInt(1), at[0] + rect.optInt(2), at[1] + rect.optInt(3))))
            }
        }
        r.onEvent(o.toString())
        if (s.pickOnly && o.optString("kind") == "Pick") finishRpaRecording(true)
    }

    // endregion

    override fun onRecordedStep(tabId: String, json: String) {
        if (rpaRequest != null && _rpaRecording.value?.tabId == tabId) { onRpaStep(json); return }
        val session = _recording.value ?: return
        if (session.tabId != tabId) return
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return
        val action = runCatching { com.kaivoflow.core.browser.RpaAction.valueOf(o.optString("action")) }.getOrNull() ?: return
        val step = com.kaivoflow.core.browser.RpaStep(
            action = action, selector = o.optString("selector"), xpath = o.optString("xpath"), text = o.optString("text"),
            value = o.optString("value"), fromVault = o.optBoolean("fromVault"),
        )
        _recording.value = session.copy(steps = com.kaivoflow.core.browser.RecordingRules.add(session.steps, step), extractNext = false)
    }

    private fun recordNavigation(tabId: String, url: String) {
        val session = _recording.value ?: return
        if (session.tabId != tabId || !url.startsWith("http")) return
        _recording.value = session.copy(steps = com.kaivoflow.core.browser.RecordingRules.add(session.steps, com.kaivoflow.core.browser.RpaStep(com.kaivoflow.core.browser.RpaAction.Open, url = url)))
    }

    fun recordWait(seconds: Int) {
        val s = _recording.value ?: return
        _recording.value = s.copy(steps = s.steps + com.kaivoflow.core.browser.RpaStep(com.kaivoflow.core.browser.RpaAction.Wait, waitMs = seconds * 1000L))
    }

    /** The next tap reads the element's text instead of tapping it. */
    fun recordExtractNext() {
        val s = _recording.value ?: return
        _recording.value = s.copy(extractNext = true)
        engine.evaluate(s.tabId, com.kaivoflow.feature.browser.scripts.RpaScripts.setMode("extract"))
        emit(BrowserEvent.Message("Tap the text you want to read"))
    }

    fun recordUndo() { val s = _recording.value ?: return; if (s.steps.size > 1) _recording.value = s.copy(steps = s.steps.dropLast(1)) }

    fun stopRecording(name: String?) {
        val s = _recording.value ?: return
        _recording.value = null
        scriptHost.recordingTab = null
        engine.evaluate(s.tabId, com.kaivoflow.feature.browser.scripts.RpaScripts.STOP)
        if (name == null) { emit(BrowserEvent.Message("Recording discarded")); return }
        val rec = com.kaivoflow.core.browser.Recording(
            id = UUID.randomUUID().toString(), name = name.ifBlank { "Automation " + (UrlResolver.hostOf(s.startUrl) ?: "") },
            startUrl = s.startUrl, steps = s.steps.drop(1).let { if (it.firstOrNull()?.action == com.kaivoflow.core.browser.RpaAction.Open && it.first().url == s.startUrl) it.drop(1) else it },
            createdAt = System.currentTimeMillis(),
        )
        recordings.save(rec)
        emit(BrowserEvent.Message("Saved \"${rec.name}\" with ${rec.steps.size} steps", "Open") { openSheet(BrowserSheet.Automation(1)) })
    }

    /** Plays a recording in a new tab you can watch. */
    fun runRecording(rec: com.kaivoflow.core.browser.Recording) {
        dismissSheet()
        val tab = newTab(rec.startUrl, select = true, afterCurrent = true)
        runner.run(rec, tab) { log -> emit(BrowserEvent.Message(if (log.ok) "\"${rec.name}\" finished" + (log.extracted.firstOrNull()?.let { ": ${it.take(60)}" } ?: "") else "\"${rec.name}\": ${log.message}", if (log.extracted.isNotEmpty()) "Copy" else null) { emit(BrowserEvent.Copy(log.extracted.joinToString("\n"))) }) }
    }

    fun runRecordingInBackground(rec: com.kaivoflow.core.browser.Recording) {
        runner.run(rec, null) { log -> emit(BrowserEvent.Message((if (log.ok) "Done in background: " else "Failed in background: ") + rec.name + " · " + log.message)) }
        emit(BrowserEvent.Message("Running \"${rec.name}\" in the background"))
    }

    fun stopRun() = runner.stop()

    /** The tab that can float (a web page, not the start page). */
    fun floatableTab(): String? = currentTab?.id?.takeIf { currentPage()?.isStartPage == false }

    fun openFloating() { dismissSheet(); emit(BrowserEvent.FloatWindow) }

    // endregion

    // region Developer tools

    /** Runs a page script for the developer tools and hands back its string result (unquoted). */
    fun devRun(script: String, callback: (String) -> Unit = {}) {
        val id = currentId ?: return callback("")
        engine.evaluate(id, script) { raw -> callback(unquote(raw)) }
    }

    fun devConsole(code: String, callback: (String) -> Unit) = devRun(com.kaivoflow.feature.browser.engine.DevScripts.run(code), callback)

    fun devTabId(): String? = currentId

    /** Response headers of the current page (a fresh request with the page's cookies). */
    fun devHeaders(callback: (List<Pair<String, String>>) -> Unit) {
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
    fun curlFor(url: String): String {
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

    fun cookieList(): List<Pair<String, String>> {
        val url = currentPage()?.url?.takeIf { it.startsWith("http") } ?: return emptyList()
        return engine.cookieFor(url, currentTab?.incognito == true).orEmpty().split(';').mapNotNull { p ->
            val t = p.trim(); val eq = t.indexOf('=')
            if (eq <= 0) null else t.substring(0, eq) to t.substring(eq + 1)
        }
    }

    fun setCookie(name: String, value: String) {
        val url = currentPage()?.url?.takeIf { it.startsWith("http") } ?: return
        engine.setCookie(url, "$name=$value; Path=/; Max-Age=31536000", currentTab?.incognito == true)
    }

    fun deleteCookie(name: String) {
        val host = currentHost() ?: return
        engine.deleteCookie(host, name, currentTab?.incognito == true)
    }

    fun setTabUserAgent(ua: String?) {
        val id = currentId ?: return
        engine.setUserAgent(id, ua)
        emit(BrowserEvent.Message(if (ua == null) "Normal user agent" else "This tab now identifies as: ${ua.take(60)}…"))
    }

    private var refreshJob: kotlinx.coroutines.Job? = null
    private val _autoRefresh = MutableStateFlow(0)
    /** Seconds between automatic reloads of the current tab; 0 = off. */
    val autoRefresh: StateFlow<Int> = _autoRefresh.asStateFlow()

    fun setAutoRefresh(seconds: Int) {
        refreshJob?.cancel()
        _autoRefresh.value = seconds
        val id = currentId ?: return
        if (seconds <= 0) return
        refreshJob = viewModelScope.launch {
            while (true) { kotlinx.coroutines.delay(seconds * 1000L); engine.peek(id)?.reload() ?: break }
        }
        emit(BrowserEvent.Message("Reloading this tab every $seconds s"))
    }

    fun shareText(text: String, fileName: String, mime: String = "text/plain") = emit(BrowserEvent.ShareText(text, fileName, mime))

    private fun unquote(raw: String?): String = runCatching {
        if (raw == null || raw == "null") "" else if (raw.startsWith("\"")) org.json.JSONTokener(raw).nextValue() as String else raw
    }.getOrDefault(raw.orEmpty())

    // endregion

    private fun parseJson(raw: String?): org.json.JSONObject? = runCatching {
        val unquoted = if (raw != null && raw.startsWith("\"")) org.json.JSONTokener(raw).nextValue() as String else raw
        org.json.JSONObject(unquoted ?: return null)
    }.getOrNull()

    private fun currentPage(): PageState? = currentId?.let { _pages.value[it] }

    private fun emit(event: BrowserEvent) { _events.tryEmit(event) }

    fun toast(text: String) = emit(BrowserEvent.Message(text))

    override fun onCleared() {
        if (engine.listener === this) engine.listener = null
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        _fullscreen.value = null
        super.onCleared()
    }
}
