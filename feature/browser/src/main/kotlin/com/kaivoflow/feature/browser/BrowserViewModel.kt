package com.kaivoflow.feature.browser

import com.kaivoflow.feature.browser.engine.continueWithoutOtr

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
    /** AI work council hosted by the browser's own tab workspace. */
    data object Council : BrowserSheet
    data object Tabs : BrowserSheet
    data object Captured : BrowserSheet
    data class Download(val draft: DownloadDraft) : BrowserSheet
    data class LongPress(val hit: HitInfo) : BrowserSheet
    data class Library(val showHistory: Boolean, val saved: Boolean = false, val readLater: Boolean = false) : BrowserSheet
    data object ClearData : BrowserSheet
    data class Ssl(val handler: SslErrorHandler, val error: SslError) : BrowserSheet
    data class SitePermissionAsk(val origin: String, val what: String, val onAnswer: (Boolean) -> Unit) : BrowserSheet
    data class ExternalApp(val url: String) : BrowserSheet
    data object Downloads : BrowserSheet
    data object LongPressEditor : BrowserSheet
    data class HideElement(val hit: HitInfo) : BrowserSheet
    data class Preview(val url: String, val blockImages: Boolean) : BrowserSheet
    data object Grabber : BrowserSheet
    data class GroupPicker(val url: String?, val tabId: String?) : BrowserSheet
    /** Per-site panel: what is blocked, and every setting for this site. */
    data class Site(val host: String) : BrowserSheet
    data object Passwords : BrowserSheet
    data class SavePassword(val host: String, val username: String, val password: String, val update: Boolean) : BrowserSheet
    data class Qr(val text: String, val title: String) : BrowserSheet
    data class QrResult(val text: String) : BrowserSheet
    /** Scripts & extensions that run on matching sites. [tab] 0 = single scripts, 1 = extensions. */
    data object Automation : BrowserSheet
    /** Developer tools ("god mode"): console, network, storage, cookies, page info and power tools. */
    data object DevTools : BrowserSheet
    data class Duplicate(val draft: DownloadDraft, val existingId: String, val existingName: String) : BrowserSheet
    data class PermissionAsk(val host: String, val what: String, val onAnswer: (allow: Boolean, remember: Boolean) -> Unit) : BrowserSheet
    /** Optional add-ons (Bear, FFmpeg): install, update, remove. */
    data object Plugins : BrowserSheet
    /** What the open page can learn about the phone, and which Shields protect it. */
    data object PrivacyCheck : BrowserSheet
    /** Search every browser action, tab, bookmark and setting. */
    data object Commands : BrowserSheet
    /** Pages watched for changes. */
    data object Watches : BrowserSheet
    data object Torrents : BrowserSheet
    /** 🐻 Bear's playground for the given page. */
    data class Bear(val context: com.kaivoflow.feature.browser.plugins.BearContext) : BrowserSheet
}

/** "Sign in as …" chip shown over a page that has a password field and saved logins for its site. */
data class LoginChip(val tabId: String, val host: String, val logins: List<com.kaivoflow.core.browser.SavedLogin>)


sealed interface BrowserEvent {
    data class Message(val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null) : BrowserEvent
    data class Launch(val intent: Intent) : BrowserEvent
    data class Copy(val text: String) : BrowserEvent
    data class FileChooser(val intent: Intent) : BrowserEvent
    data class RuntimePermissions(val permissions: List<String>, val onResult: (Boolean) -> Unit) : BrowserEvent
    data object Exit : BrowserEvent
    data class ShareFile(val uri: Uri, val mime: String) : BrowserEvent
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
    internal val settingsStore: BrowserSettingsStore,
    internal val libraryStore: BrowserLibraryStore,
    val engine: BrowserEngine,
    internal val downloads: DownloadStarter,
    val downloadEngine: com.kaivoflow.feature.browser.download.DownloadEngine,
    internal val adBlockRepo: AdBlockRepository,
    val passwords: com.kaivoflow.feature.browser.data.PasswordStore,
    val scriptHost: com.kaivoflow.feature.browser.scripts.ScriptHost,
    private val browserMonitor: com.kaivoflow.feature.browser.monitor.BrowserMonitor,
    val torrents: com.kaivoflow.feature.browser.torrent.TorrentEngine,
    val browserMcpSessions: com.kaivoflow.feature.browser.mcp.BrowserMcpSessionRegistry,
    private val browserMcpAccess: com.kaivoflow.feature.browser.mcp.BrowserMcpAccessStore,
    val browserMcpServer: com.kaivoflow.feature.browser.mcp.BrowserMcpServer,
) : ViewModel(), EngineListener {

    val settings: StateFlow<BrowserSettings> = settingsStore.settings
    val library: StateFlow<BrowserLibrary> = libraryStore.library
    val adRuleCount: StateFlow<Int> = adBlockRepo.ruleCount

    internal val _tabs = MutableStateFlow(TabsState())
    val tabs: StateFlow<TabsState> = _tabs.asStateFlow()

    internal val _pages = MutableStateFlow<Map<String, PageState>>(emptyMap())
    val pages: StateFlow<Map<String, PageState>> = _pages.asStateFlow()

    internal val _captures = MutableStateFlow<Map<String, CaptureList>>(emptyMap())
    val captures: StateFlow<Map<String, CaptureList>> = _captures.asStateFlow()

    private val _captureFilter = MutableStateFlow(CaptureFilter())
    val captureFilter: StateFlow<CaptureFilter> = _captureFilter.asStateFlow()

    internal val _sheet = MutableStateFlow<BrowserSheet>(BrowserSheet.None)
    val sheet: StateFlow<BrowserSheet> = _sheet.asStateFlow()

    private val _find = MutableStateFlow<FindState?>(null)
    val find: StateFlow<FindState?> = _find.asStateFlow()

    internal val _fullscreen = MutableStateFlow<Pair<View, WebChromeClient.CustomViewCallback>?>(null)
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
        // Local crash log: told about once, next time the browser opens; shared only if the person taps Share.
        com.kaivoflow.feature.browser.data.CrashLog.install(engine.app)
        viewModelScope.launch {
            kotlinx.coroutines.delay(1_500)
            val report = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.kaivoflow.feature.browser.data.CrashLog.takeUnseen(engine.app) } ?: return@launch
            emit(BrowserEvent.Message("KaivoFlow closed unexpectedly last time", "Share report") {
                emit(BrowserEvent.ShareText(report, "kaivoflow-crash.txt", "text/plain"))
            })
        }
        // Tabs that must stay alive when the browser puts old tabs to sleep to save memory.
        engine.keepAwake = { id ->
            com.kaivoflow.feature.browser.floating.FloatingBrowserService.floatingTab.value == id ||
                engine.hawk.status.value[id]?.let { it.recording || it.saving || it.finding } == true
        }
        val s = settingsStore.settings.value
        val saved = libraryStore.savedTabs.value
        _tabs.value = if (s.restoreTabs && saved.tabs.isNotEmpty()) saved else TabsState()
        _pages.value = _tabs.value.tabs.associate { it.id to PageState(url = it.url, title = it.title) }
        // Tabs nobody opened for a long time are closed (if the person asked for that).
        val (pruned, stale) = _tabs.value.closeInactive(System.currentTimeMillis(), s.closeInactiveTabsDays)
        if (stale.isNotEmpty()) { _tabs.value = pruned; _pages.update { it - stale.toSet() } }
        if (_tabs.value.tabs.isEmpty()) newTab(select = true)
        browserMcpSessions.attach(this)
        browserMcpServer.start()
        var knownGroupIds = _tabs.value.groups.map { it.id }.toSet()
        _tabs.drop(1).onEach { state ->
            val currentGroupIds = state.groups.map { it.id }.toSet()
            (knownGroupIds - currentGroupIds).forEach(::disableBrowserMcp)
            knownGroupIds = currentGroupIds
            libraryStore.saveTabs(state)
        }.launchIn(viewModelScope)
        if (stale.isNotEmpty()) emit(BrowserEvent.Message("Closed ${stale.size} tabs you hadn't used in ${s.closeInactiveTabsDays} days"))
    }

    internal val _loginChip = MutableStateFlow<LoginChip?>(null)
    val loginChip: StateFlow<LoginChip?> = _loginChip.asStateFlow()
    internal var unlockedUntil = 0L

    internal val _pipFill = MutableStateFlow(false)
    /** The page's video was stretched over the page for picture-in-picture (outside full-screen). */
    val pipFill: StateFlow<Boolean> = _pipFill.asStateFlow()

    // region Tabs & navigation

    val currentTab: BrowserTab? get() = _tabs.value.selected
    internal val currentId: String? get() = _tabs.value.selectedId

    fun newTab(url: String? = null, incognito: Boolean = currentTab?.incognito ?: false, select: Boolean = true, afterCurrent: Boolean = false, groupId: String? = null): String {
        val now = System.currentTimeMillis()
        val tab = BrowserTab(
            id = UUID.randomUUID().toString(),
            url = url ?: settings.value.homepage,
            incognito = incognito,
            desktopMode = settings.value.desktopModePersistent && (currentTab?.desktopMode ?: false),
            openedAt = now,
            lastActiveAt = now,
            groupId = groupId,
        )
        _tabs.update { it.open(tab, select = select, afterCurrent = afterCurrent) }
        _pages.update { it + (tab.id to PageState(url = tab.url)) }
        engine.register(tab)
        return tab.id
    }

    internal val _thumbs = MutableStateFlow<Map<String, androidx.compose.ui.graphics.ImageBitmap>>(emptyMap())
    /** Pictures of tabs for the tab switcher, taken when a tab is left or the switcher opens. */
    val thumbs: StateFlow<Map<String, androidx.compose.ui.graphics.ImageBitmap>> = _thumbs.asStateFlow()

    /** Takes a picture of [tabId] (default: the showing tab) for the switcher. Start pages need none. */
    fun captureThumb(tabId: String? = currentId) {
        val id = tabId ?: return
        if (_pages.value[id]?.isStartPage == true) { _thumbs.update { it - id }; return }
        engine.thumbnail(id)?.let { bmp ->
            // Newest last; only the tabs used most recently keep a picture (each is a few hundred KB).
            _thumbs.update { old -> (old - id + (id to bmp.asImageBitmap())).let { m -> if (m.size > MAX_THUMBS) m.entries.drop(m.size - MAX_THUMBS).associate { it.toPair() } else m } }
        }
    }

    /** A group to open in the tab switcher when it next appears (from the group bar's "show all"). */
    var groupToOpen: String? = null

    fun openGroupInSwitcher(groupId: String) { groupToOpen = groupId; openSheet(BrowserSheet.Tabs) }

    /** Exposes this group through the device-wide BrowserMCP credential. */
    fun enableBrowserMcp(groupId: String): Boolean {
        val group = _tabs.value.groups.firstOrNull { it.id == groupId && !it.incognito } ?: return false
        if (_tabs.value.tabs.none { it.groupId == group.id && !it.incognito }) return false
        browserMcpAccess.setGroupEnabled(groupId, true)
        browserMcpServer.refresh()
        return true
    }

    fun disableBrowserMcp(groupId: String) {
        browserMcpAccess.setGroupEnabled(groupId, false)
        browserMcpServer.refresh()
    }

    fun isBrowserMcpEnabled(groupId: String): Boolean = browserMcpAccess.isGroupEnabled(groupId)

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
        tab.groupId?.takeIf { groupId -> _tabs.value.groups.none { it.id == groupId } }?.let(::disableBrowserMcp)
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
        _thumbs.update { it - ids.toSet() }
        if (_tabs.value.tabs.isEmpty()) newTab(incognito = false)
    }

    fun closeOtherTabs(keep: String) {
        val ids = _tabs.value.tabs.filter { it.id != keep }.map { it.id }
        ids.forEach(engine::destroy)
        _tabs.update { it.closeOthers(keep) }
        _pages.update { it - ids.toSet() }
        _captures.update { it - ids.toSet() }
        _thumbs.update { it - ids.toSet() }
    }

    fun moveTab(from: Int, to: Int) = _tabs.update { it.move(from, to) }

    /** Address bar submit. */
    fun navigate(input: String) {
        val tab = currentTab ?: return
        if (isMagnet(input)) { addMagnet(input); return }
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
        // The old page's title does not belong to the new address (it named files downloaded from a typed link).
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).let { p -> p.copy(url = url, title = if (p.url == url) p.title else "", loading = !UrlResolver.isInternal(url), progress = 5) }) }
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
    fun removeHistory(url: String) = libraryStore.removeHistory(url)

    private companion object { const val HISTORY_PAGE = 300; const val MAX_THUMBS = 24 }

    // region History sheet: straight from the database, searched, growing as it is scrolled.

    private val _historyQuery = MutableStateFlow("")
    val historyQuery: StateFlow<String> = _historyQuery.asStateFlow()
    private val historyLimit = MutableStateFlow(HISTORY_PAGE)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val historyRows: StateFlow<List<com.kaivoflow.core.browser.HistoryEntry>> =
        kotlinx.coroutines.flow.combine(_historyQuery.debounceQuery(), historyLimit) { q, n -> q to n }
            .flatMapLatest { (q, n) -> libraryStore.searchHistory(q, n) }
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptyList())

    fun searchHistory(query: String) { _historyQuery.value = query; historyLimit.value = HISTORY_PAGE }
    fun loadMoreHistory() { if (historyRows.value.size >= historyLimit.value) historyLimit.value += HISTORY_PAGE }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun StateFlow<String>.debounceQuery() = kotlinx.coroutines.flow.flow {
        emit(value)
        drop(1).debounce(250).collect { emit(it) }
    }.distinctUntilChanged()

    // endregion

    // region Home page monitor

    /** Live readings for the home page: runs only while it is being collected (the home page is on screen). */
    val monitor: kotlinx.coroutines.flow.Flow<com.kaivoflow.feature.browser.monitor.MonitorSnapshot> get() = browserMonitor.snapshots()
    val pagesAlive: StateFlow<BrowserEngine.MemoryUse> get() = engine.memory

    /** The last seven days from the history database: visits per day (oldest first), top sites, sites today. */
    data class WeekUse(val pages: List<Int> = List(7) { 0 }, val topSites: List<Pair<String, Int>> = emptyList(), val sitesToday: Int = 0)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val weekUse: kotlinx.coroutines.flow.Flow<WeekUse> get() {
        val midnight = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val start = midnight - 6 * 86_400_000L
        return kotlinx.coroutines.flow.combine(
            libraryStore.visitTimesSince(start),
            libraryStore.topSitesSince(start, 5),
            libraryStore.topSitesSince(midnight, 1_000),
        ) { times, top, today ->
            val perDay = IntArray(7)
            times.forEach { t -> perDay[((t - start) / 86_400_000L).toInt().coerceIn(0, 6)]++ }
            WeekUse(perDay.toList(), top, today.size)
        }
    }

    /** Puts every page not on screen to sleep; they wake with their history when opened again. */
    fun freeUpMemory() {
        val n = engine.sleepAll()
        System.gc()
        emit(BrowserEvent.Message(if (n == 0) "Memory is already lean" else "Freed $n background page${if (n == 1) "" else "s"}: they reload when you open them"))
    }

    /** Adds [seconds] of time to the site on screen (not for private tabs or the home page). */
    fun tickTimeOnSite(seconds: Long) {
        val tab = currentTab ?: return
        if (tab.incognito) return
        val url = _pages.value[tab.id]?.url ?: return
        if (!url.startsWith("http")) return
        val host = UrlResolver.hostOf(url)?.removePrefix("www.") ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) { browserMonitor.addTime(host, seconds) }
    }

    fun copyText(text: String, what: String = "Link") { emit(BrowserEvent.Copy(text)); emit(BrowserEvent.Message("$what copied")) }

    // endregion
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
        if (history) libraryStore.clearHistory()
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
        if (settings.value.clearHistoryOnExit) libraryStore.clearHistory()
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

    /** Opens 🐻 Bear on [url] (the current page when null), with the browser's cookies and user agent for it. */
    fun openBear(url: String? = null) {
        val tab = currentTab
        val target = url ?: currentPage()?.url.orEmpty()
        val ctx = com.kaivoflow.feature.browser.plugins.BearContext(
            url = target,
            title = currentPage()?.title,
            cookies = target.takeIf { it.startsWith("http") }?.let { engine.cookieFor(it, tab?.incognito == true) },
            userAgent = tab?.let { engine.peek(it.id)?.settings?.userAgentString },
        )
        _sheet.value = BrowserSheet.Bear(ctx)
    }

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
        val titleName = MediaSniffer.usableTitle(pageTitle)?.let { MediaSniffer.fileName(draft.url, null, draft.mime, it, preferTitle = true) }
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
        if (!tab.incognito) libraryStore.visit(url, title.orEmpty(), System.currentTimeMillis())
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
        if (tab?.incognito == false && url != null) libraryStore.retitle(url, title)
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

    internal fun onMediaFoundKind(tabId: String, pieceUrl: String, mime: String?, kind: MediaKind, pageTitle: String? = null) {
        // A slice request (bytestart/byteend) stands for the whole file: offer that, once.
        val url = MediaSniffer.wholeFile(pieceUrl)
        val s = settings.value
        val page = _pages.value[tabId]
        val title = MediaSniffer.usableTitle(pageTitle) ?: MediaSniffer.usableTitle(page?.title)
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

    override fun onBlocked(tabId: String, url: String) {
        browserMonitor.onBlocked(url)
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
        // A download opened in a new tab has no title of its own: use the page it came from. A link typed or opened
        // straight in this tab has no page either: the title still shown is the previous page's, so none is used.
        val direct = _pages.value[tabId]?.url == request.url
        val fromOpener = popupOpener[tabId]?.let { _pages.value[it]?.title }?.takeIf { it.isNotBlank() }
        val title = if (direct) fromOpener else request.pageTitle?.takeIf { it.isNotBlank() && !it.startsWith("http") && it != "about:blank" }
            ?: fromOpener
            ?: _pages.value[tabId]?.title
        if (!isBlob && torrents.installed && isTorrentFile(name, request.mime)) addTorrentFromUrl(request.url, request.userAgent, request.pageUrl)
        else showEditor(if (isBlob) draft else named(draft, title, request.contentDisposition))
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
        // Asking and blocking are decided before this (popupDecision); here the pop-up is allowed. One opened
        // without a tap goes to the background so it cannot take over the screen.
        val opener = _tabs.value.tabs.firstOrNull { it.id == tabId }
        val background = !userGesture
        val id = newTab(url = "about:blank", incognito = opener?.incognito ?: false, select = !background, afterCurrent = true)
        popupOpener[id] = tabId
        // Its first address is checked against the pop-up rules before anything shows.
        engine.markPopup(id, UrlResolver.hostOf(_pages.value[tabId]?.url))
        opener?.groupId?.let { gid -> _tabs.update { it.addToGroup(id, gid) } }
        if (background) emit(BrowserEvent.Message("A page opened a new tab", "Show") { selectTab(id) })
        return id
    }

    // region Pop-up control (1DM+ style)

    /** A pop-up or jump waiting for the person's answer in the bar at the bottom. */
    data class PopupAsk(val tabId: String, val url: String, val jump: Boolean, val fromHost: String?)

    private val _popupAsk = MutableStateFlow<PopupAsk?>(null)
    val popupAsk: StateFlow<PopupAsk?> = _popupAsk.asStateFlow()

    private fun popupPolicy(tabId: String) = com.kaivoflow.core.browser.SiteRules.effective(settings.value, UrlResolver.hostOf(_pages.value[tabId]?.url)).popups

    override fun popupDecision(tabId: String, userGesture: Boolean): com.kaivoflow.feature.browser.engine.PopupDecision {
        val openerUrl = _pages.value[tabId]?.url.orEmpty()
        val openerHost = UrlResolver.hostOf(openerUrl)
        val openerPath = openerUrl.substringAfter(openerHost.orEmpty()).substringBefore('?').lowercase()
        // Claude's Google Identity Services flow requires a real window.open child with window.opener intact.
        // The generic Ask flow probes the URL and later opens a fresh tab, which severs that opener relationship
        // and leaves Google's /gsi/transform callback permanently blank. Allow only a user-initiated popup from
        // Claude's sign-in route; the child still passes through markPopup/blockAdNavigation on first navigation.
        val claudeOAuthPopup = userGesture && openerHost == "claude.ai" &&
            (openerPath == "/login" || openerPath.startsWith("/auth") || openerPath.startsWith("/oauth"))
        if (claudeOAuthPopup) return com.kaivoflow.feature.browser.engine.PopupDecision.Open

        val p = popupPolicy(tabId)
        return when {
            p.askPopups -> com.kaivoflow.feature.browser.engine.PopupDecision.Ask
            p.blockPopups -> com.kaivoflow.feature.browser.engine.PopupDecision.Block
            else -> com.kaivoflow.feature.browser.engine.PopupDecision.Open
        }
    }

    override fun jumpDecision(tabId: String, url: String, userGesture: Boolean, tappedLink: Boolean): com.kaivoflow.feature.browser.engine.PopupDecision {
        if (tappedLink) return com.kaivoflow.feature.browser.engine.PopupDecision.Open
        val p = popupPolicy(tabId)
        return when {
            p.blockJumps -> com.kaivoflow.feature.browser.engine.PopupDecision.Block
            p.askJumps -> com.kaivoflow.feature.browser.engine.PopupDecision.Ask
            else -> com.kaivoflow.feature.browser.engine.PopupDecision.Open
        }
    }

    override fun onPopupTarget(tabId: String, url: String, jump: Boolean, ask: Boolean) {
        val from = UrlResolver.hostOf(_pages.value[tabId]?.url)
        if (ask) { _popupAsk.value = PopupAsk(tabId, url, jump, from); return }
        onBlocked(tabId, url)
        emit(BrowserEvent.Message(if (jump) "Blocked a jump to ${UrlResolver.hostOf(url) ?: "another site"}" else "Pop-up blocked", "Open") { newTab(url, afterCurrent = true) })
    }

    /** The answer from the pop-up bar. [yes] opens it (in the background when asked); [closeCurrent] closes the page that asked. */
    fun answerPopup(yes: Boolean, background: Boolean = false, closeCurrent: Boolean = false) {
        val ask = _popupAsk.value ?: return
        _popupAsk.value = null
        if (!yes) { onBlocked(ask.tabId, ask.url); return }
        if (ask.jump && !background && !closeCurrent) { openIn(ask.tabId, ask.url); return }
        val incognito = _tabs.value.tabs.firstOrNull { it.id == ask.tabId }?.incognito ?: false
        newTab(ask.url, incognito = incognito, select = !background, afterCurrent = true)
        if (closeCurrent && _tabs.value.tabs.size > 1) closeTab(ask.tabId)
    }

    fun previewPopup() { _popupAsk.value?.let { _sheet.value = BrowserSheet.Preview(it.url, false) } }

    /** A sensitive site (Request-OTR) waiting for "open privately" or "continue here". */
    data class OtrAsk(val tabId: String, val url: String)

    private val _otrAsk = MutableStateFlow<OtrAsk?>(null)
    val otrAsk: StateFlow<OtrAsk?> = _otrAsk.asStateFlow()

    override fun onRequestOtr(tabId: String, url: String) { _otrAsk.value = OtrAsk(tabId, url) }

    /** [private] opens the site in a new private tab; otherwise it opens here and is not asked about again. */
    fun answerOtr(private: Boolean) {
        val ask = _otrAsk.value ?: return
        _otrAsk.value = null
        if (private) newTab(ask.url, incognito = true, afterCurrent = true)
        else engine.continueWithoutOtr(ask.tabId, ask.url)
    }

    /** What the open page can read about the phone (the privacy check sheet). */
    fun privacyCheck(onResult: (Map<String, String>) -> Unit) {
        val id = currentTab?.id ?: return onResult(emptyMap())
        engine.evaluate(id, com.kaivoflow.feature.browser.engine.FINGERPRINT_REPORT_JS) { raw ->
            val map = runCatching {
                val txt = org.json.JSONTokener(raw ?: "null").nextValue() as? String ?: "{}"
                val o = org.json.JSONObject(txt)
                o.keys().asSequence().associateWith { o.optString(it) }
            }.getOrDefault(emptyMap())
            onResult(map)
        }
    }

    // endregion

    // region 🦅 Hawk

    val hawkStatus: StateFlow<Map<String, com.kaivoflow.feature.browser.engine.HawkStatus>> = engine.hawk.status

    fun hawkStart() {
        val id = currentId ?: return
        dismissSheet()
        engine.hawk.start(id, settings.value.hawkSpeed)
    }

    fun hawkStop() { currentId?.let(engine.hawk::stop) }
    fun hawkCancel() { currentId?.let(engine.hawk::cancel) }
    fun setHawkSpeed(speed: Int) {
        settingsStore.update { it.copy(hawkSpeed = speed.coerceIn(0, 16)) }
        currentId?.let { engine.hawk.setSpeed(it, speed) }
    }
    /** Media3 conversion of a finished download; runs on even when the downloads sheet closes. */
    fun convertDownload(id: String, preset: com.kaivoflow.feature.browser.media.ConvertPreset) {
        toast("Converting: ${preset.label}… (keep the app open)")
        viewModelScope.launch {
            runCatching { downloadEngine.convert(id, preset) {} }
                .onSuccess { emit(BrowserEvent.Message("Converted: saved as a new download", "Show") { openSheet(BrowserSheet.Downloads) }) }
                .onFailure { toast("Couldn't convert: ${it.message}") }
        }
    }

    fun hawkDismiss() { currentId?.let(engine.hawk::dismiss) }

    override fun onHawkDirect(tabId: String, url: String, title: String, pageUrl: String?) {
        val kind = MediaSniffer.kindOf(url) ?: MediaKind.Video
        requestDownload(CapturedMedia(url = url, kind = kind, fileName = MediaSniffer.fileName(url, pageTitle = null), pageUrl = pageUrl ?: currentPage()?.url, pageTitle = title.ifBlank { currentPage()?.title }))
    }

    override fun onHawkSaved(tabId: String, file: java.io.File, title: String, pageUrl: String?) {
        viewModelScope.launch {
            runCatching {
                val ext = file.extension
                // The page's title names the file when the playing frame knows none.
                val name = title.ifBlank { _pages.value[tabId]?.title.orEmpty() }.ifBlank { "Recording" }
                downloadEngine.addFinished(file, "${MediaSniffer.sanitize(name.take(120))}.$ext", MediaKind.Video, if (ext == "webm") "video/webm" else "video/mp4", pageUrl, pageUrl ?: "hawk:recording")
            }.onSuccess { emit(BrowserEvent.Message("🦅 Recording saved to Downloads", "Show") { openSheet(BrowserSheet.Downloads) }) }
                .onFailure { emit(BrowserEvent.Message("Could not save the recording: ${it.message}")) }
            file.delete()
        }
    }

    // endregion

    override fun onAdNavigationBlocked(tabId: String, url: String, popup: Boolean) {
        onBlocked(tabId, url)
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

    // region Split screen
    private val _split = MutableStateFlow<String?>(null)
    /** The tab shown in the second pane (null: no split). The current tab keeps the address bar. */
    val split: StateFlow<String?> = _split.asStateFlow()

    /** Shows the last used other tab (or a new one) beside the current tab. */
    fun openSplit() {
        val cur = currentTab ?: return
        // The last used other tab with a real page (a start page has nothing to show in the second pane).
        val other = _tabs.value.tabs
            .filter { it.id != cur.id && it.incognito == cur.incognito && !UrlResolver.isInternal(_pages.value[it.id]?.url ?: it.url) && (_pages.value[it.id]?.url ?: it.url).startsWith("http") }
            .maxByOrNull { it.lastActiveAt }?.id
        if (other == null) { toast("Open another page in a tab first, then split the screen"); dismissSheet(); return }
        _split.value = other
        dismissSheet()
    }

    /** Moves the address bar to the other pane. */
    fun swapSplit() {
        val other = _split.value ?: return
        val cur = currentId ?: return
        selectTab(other)
        _split.value = cur
    }

    fun closeSplit() { _split.value = null }
    // endregion

    override fun onElementPicked(tabId: String, hit: HitInfo) { _sheet.value = BrowserSheet.HideElement(hit) }

    /** Shields › Hide something: the next tap on the page picks what to hide. */
    fun pickElementToHide() {
        val id = currentTab?.id ?: return
        dismissSheet()
        engine.startElementPicker(id)
        toast("Tap what you want to hide")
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
        // Magnet links download here when the Torrent plugin is in; without it they go to another app as before.
        if (isMagnet(url) && torrents.installed) { addMagnet(url); return }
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
        _pages.update { it + (tabId to (it[tabId] ?: PageState()).copy(loading = false, progress = 100)) }
        // A tab in the background is simply loaded again when it is opened; only the one on screen says so.
        if (tabId != currentId) return
        _tabs.value.tabs.firstOrNull { it.id == tabId }?.let { engine.obtain(it) }
        emit(BrowserEvent.Message("This page ran out of memory and was loaded again"))
    }

    // endregion

    internal fun launchExternal(url: String) {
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
    // endregion

    // region Long press & page tools
    internal val _maskTick = MutableStateFlow(0)
    val maskTick: StateFlow<Int> = _maskTick.asStateFlow()
    /** Set by the screen: where shared files go and how they become content URIs. */
    var shareDir: java.io.File? = null
    var shareProvider: ((java.io.File) -> Uri?)? = null

    // endregion

    // region Site settings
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

    // endregion

    // region Video, background play & picture-in-picture
    /** Set by the screen: shows or updates the media notification. */
    var mediaNotifier: ((title: String, site: String, playing: Boolean) -> Unit)? = null

    override fun onPlayback(tabId: String, playing: Boolean, title: String) {
        if (!settings.value.backgroundPlay) return
        val tab = _tabs.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (!playing && engine.mediaTab != tabId) return
        engine.mediaTab = tabId
        mediaNotifier?.invoke(title.ifBlank { _pages.value[tabId]?.title.orEmpty() }, if (tab.incognito) "Private tab" else UrlResolver.hostOf(_pages.value[tabId]?.url).orEmpty(), playing)
    }

    // endregion

    // region Screenshot, QR, backup
    // endregion

    // region Automation: site scripts

    fun scriptsHere(): List<com.kaivoflow.core.browser.SiteScript> = scriptHost.scriptsFor(currentPage()?.url)

    /** Presses the page's scripts' main action (like the extension's toolbar button). */
    fun runScriptAction() {
        val id = currentId ?: return
        dismissSheet()
        scriptHost.runAction(id) { n -> emit(BrowserEvent.Message(if (n > 0) "Script started" else "No script on this page answers that — use its buttons on the page")) }
    }

    fun reloadForScripts() { currentId?.let { engine.peek(it)?.reload() } }

    override fun onScriptToast(tabId: String, text: String) = emit(BrowserEvent.Message(text))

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
        if (rpaRequest != null && _rpaRecording.value?.tabId == tabId) onRpaStep(json)
    }

    /** The tab that can float (a web page, not the start page). */
    fun floatableTab(): String? = currentTab?.id?.takeIf { currentPage()?.isStartPage == false }

    fun openFloating() { dismissSheet(); emit(BrowserEvent.FloatWindow) }

    // endregion

    // region Developer tools
    internal var refreshJob: kotlinx.coroutines.Job? = null
    internal val _autoRefresh = MutableStateFlow(0)
    /** Seconds between automatic reloads of the current tab; 0 = off. */
    val autoRefresh: StateFlow<Int> = _autoRefresh.asStateFlow()

    // endregion

    internal fun parseJson(raw: String?): org.json.JSONObject? = runCatching {
        val unquoted = if (raw != null && raw.startsWith("\"")) org.json.JSONTokener(raw).nextValue() as String else raw
        org.json.JSONObject(unquoted ?: return null)
    }.getOrNull()

    internal fun currentPage(): PageState? = currentId?.let { _pages.value[it] }

    internal fun emit(event: BrowserEvent) { _events.tryEmit(event) }

    fun toast(text: String) = emit(BrowserEvent.Message(text))

    override fun onCleared() {
        browserMcpServer.stop()
        browserMcpSessions.detach(this)
        if (engine.listener === this) engine.listener = null
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        _fullscreen.value = null
        super.onCleared()
    }
}
