package com.kaivoflow.feature.browser

import com.kaivoflow.feature.browser.reportBrokenSite
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.VerticalSplit
import com.kaivoflow.feature.browser.explainRequest
import android.app.DownloadManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kaivoflow.core.browser.CaptureFilter
import com.kaivoflow.core.browser.CapturedMedia
import com.kaivoflow.core.browser.DarkPages
import com.kaivoflow.core.browser.LongPressItem
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.ui.BrowserDialog
import com.kaivoflow.feature.browser.ui.CapturedSheetContent
import com.kaivoflow.feature.browser.ui.PluginsSheetContent
import com.kaivoflow.feature.browser.ui.TorrentActions
import com.kaivoflow.feature.browser.ui.TorrentsSheetContent
import com.kaivoflow.feature.browser.ui.BearSheetContent
import com.kaivoflow.feature.browser.ui.ClearDataSheetContent
import com.kaivoflow.feature.browser.ui.DownloadActions
import com.kaivoflow.feature.browser.ui.DownloadSheetContent
import com.kaivoflow.feature.browser.ui.DownloadsSheetContent
import com.kaivoflow.feature.browser.ui.GrabberSheetContent
import com.kaivoflow.feature.browser.ui.GroupPickerSheetContent
import com.kaivoflow.feature.browser.ui.HideElementSheetContent
import com.kaivoflow.feature.browser.ui.LibrarySheetContent
import com.kaivoflow.feature.browser.ui.LongPressEditorContent
import com.kaivoflow.feature.browser.ui.LongPressSheetContent
import com.kaivoflow.feature.browser.ui.MenuActions
import com.kaivoflow.feature.browser.ui.MenuSheetContent
import com.kaivoflow.feature.browser.council.CouncilScreen
import com.kaivoflow.feature.browser.ui.PreviewSheetContent
import com.kaivoflow.feature.browser.ui.TabActions
import com.kaivoflow.feature.browser.ui.TabsSheetContent
import java.io.File
import kotlinx.coroutines.launch

/** Every sheet and dialog the browser can show, driven by [BrowserViewModel.sheet]. */
@Composable
internal fun BrowserSheets(
    viewModel: BrowserViewModel,
    sheet: BrowserSheet,
    page: PageState,
    incognito: Boolean,
    captureCount: Int,
    captureItems: List<CapturedMedia>,
    captureTotal: Int,
    captureFilter: CaptureFilter,
    resourcesMode: Boolean,
    onResourcesMode: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    context: Context,
) {
    val colors = KaivoTheme.colors
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val library by viewModel.library.collectAsStateWithLifecycle()
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val pages by viewModel.pages.collectAsStateWithLifecycle()
    val downloadTasks by viewModel.downloadEngine.tasks.collectAsStateWithLifecycle()
    val downloadSpeeds by viewModel.downloadEngine.speeds.collectAsStateWithLifecycle()
    viewModel.maskTick.collectAsStateWithLifecycle().value
    val savedDir = remember { File(context.filesDir, "browser/saved") }
    var grabbing by remember { mutableStateOf(false) }
    val logins by viewModel.passwords.logins.collectAsStateWithLifecycle()
    val probes by viewModel.probes.collectAsStateWithLifecycle()
    val thumbs by viewModel.thumbs.collectAsStateWithLifecycle()
    val watches by com.kaivoflow.feature.browser.data.PageWatches.all.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.kaivoflow.feature.browser.data.PageWatches.load(context) } }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val cookieFile = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        uri?.let { u -> runCatching { context.contentResolver.openInputStream(u)?.use { it.readBytes().decodeToString() } }.getOrNull()?.let(viewModel::importCookies) }
    }
    val reveal: (com.kaivoflow.core.browser.SavedLogin, (Boolean) -> Unit) -> Unit = { l, cb -> viewModel.withUnlock("Show your password for ${l.host}") { cb(true) } }

    when (sheet) {
        is BrowserSheet.Ssl -> BrowserDialog(
            "This connection isn't private",
            "The certificate for ${UrlResolver.hostOf(sheet.error.url) ?: "this site"} could not be trusted. Someone may be trying to read what you send. Only continue if you know why.",
            confirm = "Continue anyway", dismiss = "Go back",
            onConfirm = { viewModel.answerSsl(true) }, onDismiss = { viewModel.answerSsl(false) }, danger = true,
        )
        is BrowserSheet.Duplicate -> com.kaivoflow.feature.browser.ui.DuplicateDialog(sheet.existingName, viewModel::resolveDuplicate)
        is BrowserSheet.PermissionAsk -> com.kaivoflow.feature.browser.ui.PermissionDialog(sheet.host, sheet.what) { allow, remember -> viewModel.answerPermissionAsk(allow, remember) }
        is BrowserSheet.SitePermissionAsk -> BrowserDialog(
            "Allow ${sheet.what}?",
            "${sheet.origin} wants to use your ${sheet.what}.",
            confirm = "Allow", dismiss = "Block",
            onConfirm = { viewModel.answerPermission(true) }, onDismiss = { viewModel.answerPermission(false) },
        )
        is BrowserSheet.ExternalApp -> BrowserDialog(
            "Open in another app?",
            "This page wants to open: ${sheet.url.take(160)}",
            confirm = "Open", dismiss = "Stay here",
            onConfirm = { viewModel.answerExternal(true) }, onDismiss = { viewModel.answerExternal(false) },
        )
        BrowserSheet.None -> Unit
        else -> {
            val state = rememberModalBottomSheetState(skipPartiallyExpanded = sheet !is BrowserSheet.Menu)
            ModalBottomSheet(
                onDismissRequest = viewModel::dismissSheet,
                sheetState = state,
                containerColor = colors.surfaceAtelier,
                contentColor = colors.inkPrimary,
                scrimColor = colors.canvasVoid.copy(alpha = 0.55f),
            ) {
                val close = viewModel::dismissSheet
                val menuExtras = com.kaivoflow.feature.browser.ui.MenuExtras(
                    siteSettings = viewModel::openSitePanel,
                    passwords = { viewModel.openSheet(BrowserSheet.Passwords) },
                    pip = viewModel::requestPip,
                    backgroundPlay = viewModel::toggleBackgroundPlay,
                    screenshot = viewModel::screenshot,
                    showQr = viewModel::showQr,
                    scanQr = viewModel::scanQr,
                    suggestPassword = viewModel::suggestPassword,
                    importCookies = { close(); runCatching { cookieFile.launch("*/*") } },
                    backgroundPlayOn = settings.backgroundPlay,
                    devTools = { viewModel.openSheet(BrowserSheet.DevTools) },
                    scriptAction = viewModel::runScriptAction,
                    scriptsHere = viewModel.scriptsHere().size,
                    floating = viewModel::openFloating,
                    plugins = { viewModel.openSheet(BrowserSheet.Plugins) },
                    bear = { viewModel.openBear() },
                    hawk = viewModel::hawkStart,
                    commands = { viewModel.openSheet(BrowserSheet.Commands) },
                    watches = { viewModel.openSheet(BrowserSheet.Watches) },
                    split = viewModel::openSplit,
                    watchCount = watches.size,
                    council = { viewModel.openSheet(BrowserSheet.Council) },
                )
                val menuActions = MenuActions(
                    back = { close(); viewModel.onBack() },
                    forward = { close(); viewModel.goForward() },
                    toggleBookmark = viewModel::toggleBookmark,
                    reload = { close(); viewModel.reloadOrStop() },
                    share = { close(); viewModel.share() },
                    openSettings = { close(); onOpenSettings() },
                    newTab = { close(); viewModel.newTab() },
                    switchIncognito = { close(); viewModel.switchIncognito() },
                    openTabs = { viewModel.openSheet(BrowserSheet.Tabs) },
                    openDownloads = { viewModel.openSheet(BrowserSheet.Downloads) },
                    openBookmarks = { viewModel.openSheet(BrowserSheet.Library(showHistory = false)) },
                    openHistory = { viewModel.openSheet(BrowserSheet.Library(showHistory = true)) },
                    find = viewModel::openFind,
                    toggleDesktop = { close(); viewModel.toggleDesktopMode() },
                    toggleBlockAds = { on -> viewModel.updateSettings { it.copy(blockAds = on) } },
                    toggleSiteAdBlock = viewModel::toggleSiteAdBlock,
                    toggleCapture = { on -> viewModel.updateSettings { it.copy(captureMedia = on) } },
                    toggleJavaScript = viewModel::setJavaScript,
                    toggleDark = { on -> viewModel.updateSettings { it.copy(darkPages = if (on) DarkPages.Always else DarkPages.Never) } },
                    pageResources = { onResourcesMode(true); viewModel.setCaptureFilter(CaptureFilter()); viewModel.openSheet(BrowserSheet.Captured) },
                    translate = { close(); viewModel.translatePage() },
                    openInApp = { close(); viewModel.openInOtherApp() },
                    copyLink = { close(); viewModel.copyLink() },
                    copyAllLinks = { close(); viewModel.copyAllTabLinks() },
                    cloneTab = { close(); viewModel.cloneTab() },
                    addShortcut = { close(); viewModel.addShortcut() },
                    print = {
                        close()
                        viewModel.printPage { web ->
                            val pm = context.findActivity()?.getSystemService(Context.PRINT_SERVICE) as? PrintManager
                            val name = page.title.ifBlank { "Page" }
                            pm?.print(name, web.createPrintDocumentAdapter(name), PrintAttributes.Builder().build())
                        }
                    },
                    viewSource = { close(); viewModel.viewSource() },
                    clearData = { viewModel.openSheet(BrowserSheet.ClearData) },
                    exitRemember = { close(); viewModel.exitBrowser(rememberTabs = true) },
                    exit = { close(); viewModel.exitBrowser(rememberTabs = false) },
                    toggleMask = { close(); viewModel.toggleMask() },
                    toggleMaskSite = viewModel::toggleMaskForSite,
                    grabFiles = viewModel::grabPageFiles,
                    grabber = { viewModel.openSheet(BrowserSheet.Grabber) },
                    scriptsTile = { viewModel.openSheet(BrowserSheet.Automation) },
                    savePage = { viewModel.savePage(savedDir) },
                    readLater = { viewModel.readLater(context.filesDir) },
                    savedPages = { viewModel.openSheet(BrowserSheet.Library(showHistory = false, saved = true)) },
                    bookmarkAll = viewModel::bookmarkAllTabs,
                    clipboardLinks = {
                        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                        viewModel.openLinksFromClipboard(clip?.getItemAt(0)?.coerceToText(context)?.toString())
                    },
                    addToHome = viewModel::addToHomeScreen,
                    systemDownloads = {
                        close()
                        runCatching { context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    },
                )
                when (sheet) {
                    BrowserSheet.Council -> CouncilScreen(
                        onClose = close,
                        onOpenProvider = { _, url, prompt ->
                            close()
                            if (!prompt.isNullOrBlank()) viewModel.copyText(prompt, "Council task")
                            val host = UrlResolver.hostOf(url)
                            val existing = tabs.tabs.firstOrNull { tab ->
                                val openUrl = pages[tab.id]?.url ?: tab.url
                                UrlResolver.hostOf(openUrl) == host
                            }
                            if (existing != null) viewModel.selectTab(existing.id)
                            else viewModel.newTab(url, select = true, afterCurrent = true)
                        },
                        onOpenAll = { members, chairId ->
                            close()
                            val councilGroup = tabs.groups.firstOrNull { it.name.equals("AI_Council", ignoreCase = true) }
                            val memberTabIds = members.map { (id, _, url) ->
                                val host = UrlResolver.hostOf(url)
                                val existing = if (councilGroup != null) tabs.tabsIn(councilGroup.id).firstOrNull { tab ->
                                    UrlResolver.hostOf(pages[tab.id]?.url ?: tab.url) == host
                                } else null
                                id to (existing?.id ?: viewModel.newTab(url, select = false, afterCurrent = true))
                            }
                            if (councilGroup == null && memberTabIds.isNotEmpty()) viewModel.groupTabs(memberTabIds.map { it.second }, "AI_Council")
                            else if (councilGroup != null) memberTabIds.forEach { (_, tabId) ->
                                if (tabs.tabs.firstOrNull { it.id == tabId }?.groupId != councilGroup.id) viewModel.addTabToGroup(tabId, councilGroup.id)
                            }
                            memberTabIds.firstOrNull { it.first == chairId }?.second?.let(viewModel::selectTab)
                        },
                    )
                    BrowserSheet.Menu -> {
                        val tab = viewModel.currentTab
                        MenuSheetContent(
                            page = page,
                            settings = settings,
                            incognito = incognito,
                            desktopMode = tab?.desktopMode == true,
                            bookmarked = library.isBookmarked(page.url),
                            captureCount = captureCount,
                            maskOn = viewModel.isMaskOn(),
                            activeDownloads = downloadTasks.count { it.status.isActive || it.status == com.kaivoflow.core.browser.DownloadStatus.Queued },
                            extras = menuExtras,
                            actions = menuActions,
                        )
                    }
                    BrowserSheet.Tabs -> TabsSheetContent(
                        tabs = tabs,
                        pages = pages,
                        startIncognito = incognito,
                        thumbs = thumbs,
                        startGroupId = remember { viewModel.groupToOpen.also { viewModel.groupToOpen = null } },
                        live = viewModel.engine.liveIds.collectAsStateWithLifecycle().value,
                        asList = settings.tabsAsList,
                        onAsList = { on -> viewModel.updateSettings { it.copy(tabsAsList = on) } },
                        actions = TabActions(
                            select = { viewModel.selectTab(it); close() },
                            close = viewModel::closeTab,
                            newTab = { inc -> viewModel.newTab(incognito = inc); close() },
                            closeAll = { inc -> viewModel.closeAllTabs(inc) },
                            group = { ids -> viewModel.groupTabs(ids) },
                            addToGroup = viewModel::addTabToGroup,
                            removeFromGroup = viewModel::removeTabFromGroup,
                            renameGroup = viewModel::renameGroup,
                            recolorGroup = viewModel::recolorGroup,
                            ungroup = viewModel::ungroup,
                            closeGroup = viewModel::closeGroup,
                            newTabInGroup = { gid -> viewModel.newTabInGroup(gid); close() },
                            duplicate = { id -> pages[id]?.url?.let { viewModel.newTab(it, select = false, afterCurrent = true) } },
                            closeOthers = viewModel::closeOtherTabs,
                            reorder = viewModel::reorderTab,
                            bookmarkGroup = viewModel::bookmarkGroup,
                            copyGroupLinks = viewModel::copyGroupLinks,
                            shareGroup = viewModel::shareGroup,
                            sortGroup = viewModel::sortGroup,
                            reloadGroup = viewModel::reloadGroup,
                            duplicateGroup = viewModel::duplicateGroup,
                            closeTabs = viewModel::closeTabs,
                            bookmarkTabs = viewModel::bookmarkTabs,
                            browserMcpEnabled = viewModel::isBrowserMcpEnabled,
                            browserMcp = { groupId, enabled ->
                                if (enabled) viewModel.enableBrowserMcp(groupId)
                                else { viewModel.disableBrowserMcp(groupId); true }
                            },
                        ),
                    )
                    BrowserSheet.Captured -> CapturedSheetContent(
                        items = captureItems,
                        totalCount = captureTotal,
                        filter = captureFilter,
                        allResources = resourcesMode,
                        sort = settings.captureSort,
                        onSort = viewModel::setCaptureSort,
                        onGrabPage = viewModel::grabPageFiles,
                        onFilter = viewModel::setCaptureFilter,
                        onDownload = viewModel::requestDownload,
                        onDownloadAll = viewModel::downloadMany,
                        onPreview = { m -> viewModel.openSheet(BrowserSheet.Preview(m.url, false)) },
                        onCopy = { m -> close(); copyText(context, m.url) },
                        onShare = { m -> viewModel.share(m.url, m.fileName) },
                        onRemove = { m -> viewModel.removeCapture(m.url) },
                        onClearAll = viewModel::clearCaptures,
                        onBear = { viewModel.openBear() },
                        onHawk = viewModel::hawkStart,
                    )
                    is BrowserSheet.Download -> DownloadSheetContent(
                        draft = sheet.draft,
                        folder = viewModel.downloadFolderFor(sheet.draft.kind),
                        wifiOnly = settings.wifiOnlyDownloads,
                        onStart = viewModel::startDownload,
                        onCancel = close,
                        defaultParts = com.kaivoflow.core.browser.SiteRules.effective(settings, UrlResolver.hostOf(sheet.draft.url)).maxParts,
                        probe = probes[sheet.draft.url],
                        probing = sheet.draft.url.startsWith("http") && !probes.containsKey(sheet.draft.url),
                        autoRetry = settings.autoResumeOnNetwork,
                        onPreview = { u -> close(); viewModel.newTab(u, afterCurrent = true) },
                        onCopy = { u -> copyText(context, u); viewModel.toast("Link copied") },
                        onShare = { u -> viewModel.share(u, sheet.draft.fileName) },
                    )
                    BrowserSheet.Downloads -> DownloadsSheetContent(
                        tasks = downloadTasks,
                        speeds = downloadSpeeds,
                        actions = DownloadActions(
                            pause = viewModel.downloadEngine::pause,
                            resume = viewModel.downloadEngine::resume,
                            retry = viewModel.downloadEngine::retry,
                            remove = viewModel.downloadEngine::remove,
                            open = { t -> openDownloaded(context, t) },
                            share = { t -> shareDownloaded(context, t) },
                            copyLink = { t -> copyText(context, t.url) },
                            redownload = viewModel.downloadEngine::redownload,
                            pauseAll = viewModel.downloadEngine::pauseAll,
                            resumeAll = viewModel.downloadEngine::resumeAll,
                            clearFinished = viewModel.downloadEngine::clearFinished,
                            startNow = viewModel.downloadEngine::startNow,
                            schedule = viewModel.downloadEngine::scheduleAt,
                            setWifiOnly = viewModel.downloadEngine::setWifiOnly,
                            rename = { id, name -> val n = viewModel.downloadEngine.rename(id, name); viewModel.toast(if (n != null) "Renamed to $n" else "Couldn't rename") },
                            verify = { id, hash -> scope.launch { viewModel.toast(viewModel.downloadEngine.verify(id, hash)) } },
                            copyHash = { id -> scope.launch { viewModel.downloadEngine.digest(id, "SHA-256")?.let { copyText(context, it); viewModel.toast("SHA-256 copied") } ?: viewModel.toast("Couldn't read the file") } },
                            convert = viewModel::convertDownload,
                            openTorrents = { viewModel.openSheet(BrowserSheet.Torrents) },
                            extract = { id -> viewModel.toast("Extracting…"); scope.launch { viewModel.downloadEngine.extract(id).onSuccess { (f, n) -> viewModel.toast("$n files extracted to $f") }.onFailure { viewModel.toast(it.message ?: "Couldn't extract") } } },
                        ),
                    )
                    is BrowserSheet.LongPress -> LongPressSheetContent(
                        hit = sheet.hit,
                        items = LongPressItem.resolve(settings.longPressOrder, settings.longPressHidden),
                        onAction = { item -> viewModel.runLongPress(item, sheet.hit) },
                        onEdit = { viewModel.openSheet(BrowserSheet.LongPressEditor) },
                    )
                    BrowserSheet.LongPressEditor -> LongPressEditorContent(
                        items = LongPressItem.resolve(settings.longPressOrder, settings.longPressHidden),
                        onSave = { order, hidden -> viewModel.saveLongPressMenu(order, hidden); close() },
                        onReset = { viewModel.resetLongPressMenu(); close() },
                        onCancel = close,
                    )
                    is BrowserSheet.HideElement -> HideElementSheetContent(sheet.hit) { sel -> viewModel.hideElement(sheet.hit, sel) }
                    is BrowserSheet.Preview -> PreviewSheetContent(
                        url = sheet.url,
                        blockImages = sheet.blockImages,
                        userAgent = viewModel.currentTab?.let { viewModel.engine.peek(it.id)?.settings?.userAgentString },
                        onOpenInTab = { close(); viewModel.newTab(sheet.url, afterCurrent = true) },
                    )
                    BrowserSheet.Commands -> com.kaivoflow.feature.browser.ui.CommandPaletteContent(
                        commands = remember(menuActions, menuExtras) {
                            com.kaivoflow.feature.browser.ui.browserCommands(
                                menuActions, menuExtras,
                                listOf(
                                    com.kaivoflow.feature.browser.ui.Command("Privacy check", "Privacy", androidx.compose.material.icons.Icons.Rounded.Fingerprint, "fingerprint score") { viewModel.openSheet(BrowserSheet.PrivacyCheck) },
                                    com.kaivoflow.feature.browser.ui.Command("Hide something on this page", "Privacy", androidx.compose.material.icons.Icons.Rounded.Block, "element picker ad", viewModel::pickElementToHide),
                                    com.kaivoflow.feature.browser.ui.Command("Watch this page for changes", "Tools", androidx.compose.material.icons.Icons.Rounded.NotificationsActive, "monitor price alert") { viewModel.openSheet(BrowserSheet.Watches) },
                                    com.kaivoflow.feature.browser.ui.Command("Split screen", "Tabs", androidx.compose.material.icons.Icons.Rounded.VerticalSplit, "two pages side", viewModel::openSplit),
                                ),
                            )
                        },
                        onRun = { c -> close(); c.run() },
                    )
                    BrowserSheet.Watches -> {
                        LaunchedEffect(Unit) { com.kaivoflow.feature.browser.data.PageWatches.markSeen(context) }
                        com.kaivoflow.feature.browser.ui.WatchesContent(
                            pageUrl = page.url.takeIf { !page.isStartPage },
                            pageTitle = page.title,
                            watches = watches,
                            actions = com.kaivoflow.feature.browser.ui.WatchActions(
                                add = { focus, every ->
                                    com.kaivoflow.feature.browser.data.PageWatches.add(context, page.url, page.title, focus, every)
                                    viewModel.toast("Watching. You'll get a notification when it changes")
                                },
                                remove = { id -> com.kaivoflow.feature.browser.data.PageWatches.remove(context, id) },
                                open = { url -> close(); viewModel.newTab(url, afterCurrent = true) },
                                checkNow = { com.kaivoflow.feature.browser.data.PageWatches.checkNow(context); viewModel.toast("Checking now…") },
                            ),
                        )
                    }
                    BrowserSheet.PrivacyCheck -> com.kaivoflow.feature.browser.ui.PrivacyCheckContent(UrlResolver.hostOf(page.url), page.url, settings, viewModel::privacyCheck)
                    BrowserSheet.Plugins -> PluginsSheetContent(onOpenBear = { viewModel.openBear() }, onOpenTorrents = { viewModel.openSheet(BrowserSheet.Torrents) })
                    BrowserSheet.Torrents -> TorrentsSheetContent(
                        items = viewModel.torrents.items.collectAsStateWithLifecycle().value,
                        installed = viewModel.torrents.installed,
                        actions = TorrentActions(
                            add = viewModel::addMagnet,
                            pause = { viewModel.torrents.pause(it) },
                            resume = { viewModel.torrents.resume(it) },
                            remove = { h, files -> viewModel.torrents.remove(h, files) },
                            pauseAll = { viewModel.torrents.pauseAll() },
                            installPlugin = { viewModel.openSheet(BrowserSheet.Plugins) },
                        ),
                    )
                    is BrowserSheet.Bear -> BearSheetContent(sheet.context, onOpenPlugins = { viewModel.openSheet(BrowserSheet.Plugins) }, onDone = {})
                    BrowserSheet.Grabber -> GrabberSheetContent(
                        onGrab = { urls -> grabbing = true; viewModel.grabUrls(urls) { grabbing = false } },
                        onGrabThisPage = viewModel::grabPageFiles,
                        busy = grabbing,
                    )
                    is BrowserSheet.GroupPicker -> GroupPickerSheetContent(tabs, incognito) { gid -> sheet.url?.let { viewModel.openInGroup(it, gid) } }
                    is BrowserSheet.Library -> LibrarySheetContent(
                        library = library,
                        startWithHistory = sheet.showHistory,
                        onOpen = { url -> close(); viewModel.currentTab?.let { viewModel.openIn(it.id, url) } },
                        onRemoveBookmark = viewModel::removeBookmark,
                        onRemoveHistory = viewModel::removeHistory,
                        onClearHistory = { viewModel.clearBrowsingData(history = true, cookies = false, cache = false, storage = false) },
                        startWithSaved = sheet.saved,
                        savedPages = savedDir.listFiles()?.filter { it.extension == "mht" }.orEmpty(),
                        onDeleteSaved = { f -> f.delete(); viewModel.openSheet(BrowserSheet.Library(showHistory = false, saved = true)) },
                        historyRows = viewModel.historyRows.collectAsStateWithLifecycle().value,
                        historyQuery = viewModel.historyQuery.collectAsStateWithLifecycle().value,
                        onHistoryQuery = viewModel::searchHistory,
                        onLoadMoreHistory = viewModel::loadMoreHistory,
                        startWithReadLater = sheet.readLater,
                        readLater = viewModel.readLaterList.collectAsStateWithLifecycle().value,
                        onOpenReadLater = { r -> close(); viewModel.openReadLater(context, r.url, r.archive) },
                        onSetRead = viewModel::setReadLaterRead,
                        onRemoveReadLater = viewModel::removeReadLater,
                    )
                    BrowserSheet.ClearData -> ClearDataSheetContent(viewModel::clearBrowsingData)
                    is BrowserSheet.Site -> com.kaivoflow.feature.browser.ui.SitePanelContent(
                        host = sheet.host,
                        settings = settings,
                        blocked = page.blocked,
                        secure = page.secure,
                        savedLogins = viewModel.passwords.forHost(sheet.host).size,
                        actions = com.kaivoflow.feature.browser.ui.SiteActions(
                            rule = { change -> viewModel.updateSiteRule(sheet.host, change = change) },
                            adBlock = { on -> viewModel.setSiteAdBlock(sheet.host, on) },
                            mask = { on -> viewModel.setSiteMask(sheet.host, on) },
                            clearCookies = { viewModel.clearSiteCookies(sheet.host) },
                            clearData = { viewModel.clearSiteData(sheet.host) },
                            exportCookies = { viewModel.exportSiteCookies(sheet.host) },
                            reset = { viewModel.resetSite(sheet.host) },
                            passwords = { viewModel.openSheet(BrowserSheet.Passwords) },
                            blockedUrls = { viewModel.devTabId()?.let { id -> com.kaivoflow.feature.browser.engine.DevLog.network(id).filter { it.blocked }.map { it.url } }.orEmpty() },
                            filterLists = { close(); com.kaivoflow.feature.browser.settings.BrowserSettingsNav.open("filters"); onOpenSettings() },
                            globalSettings = { close(); com.kaivoflow.feature.browser.settings.BrowserSettingsNav.open("adblock"); onOpenSettings() },
                            privacyCheck = { viewModel.openSheet(BrowserSheet.PrivacyCheck) },
                            explainBlock = { u -> viewModel.explainRequest(u).rule },
                            hideElement = viewModel::pickElementToHide,
                            reportBroken = { viewModel.reportBrokenSite(sheet.host) },
                        ),
                    )
                    BrowserSheet.Passwords -> com.kaivoflow.feature.browser.ui.PasswordsContent(
                        logins = logins,
                        initialQuery = viewModel.currentHost()?.let { h -> h.takeIf { viewModel.passwords.forHost(h).isNotEmpty() } }.orEmpty(),
                        actions = com.kaivoflow.feature.browser.ui.PasswordActions(
                            reveal = reveal,
                            copy = { t -> copyText(context, t); viewModel.toast("Copied") },
                            save = viewModel.passwords::update,
                            add = viewModel.passwords::save,
                            delete = { id -> viewModel.passwords.delete(id); viewModel.toast("Password deleted") },
                            addWithTotp = viewModel.passwords::add,
                            checkLeaks = { list, done -> viewModel.checkLeaks(list, done) },
                        ),
                    )
                    is BrowserSheet.SavePassword -> com.kaivoflow.feature.browser.ui.SavePasswordContent(
                        host = sheet.host, username = sheet.username, update = sheet.update,
                        onSave = { viewModel.savePassword(sheet.host, sheet.username, sheet.password) },
                        onNever = { viewModel.neverSaveFor(sheet.host) },
                        onDismiss = close,
                    )
                    BrowserSheet.DevTools -> com.kaivoflow.feature.browser.ui.DevToolsContent(viewModel, page, context)
                    BrowserSheet.Automation -> com.kaivoflow.feature.browser.ui.AutomationContent(viewModel, page, context)
                    is BrowserSheet.Qr -> com.kaivoflow.feature.browser.ui.QrSheetContent(
                        text = sheet.text, title = sheet.title,
                        onShare = { shareQr(context, sheet.text) },
                        onCopy = { copyText(context, sheet.text); viewModel.toast("Link copied") },
                    )
                    is BrowserSheet.QrResult -> com.kaivoflow.feature.browser.ui.QrResultContent(
                        text = sheet.text,
                        onCopy = { copyText(context, sheet.text); viewModel.toast("Copied") },
                        onSearch = { viewModel.searchText(sheet.text) },
                        onShare = { viewModel.share(sheet.text, null) },
                    )
                    else -> Text("")
                }
            }
        }
    }
}

private fun shareQr(context: Context, text: String) {
    runCatching {
        val bmp = com.kaivoflow.feature.browser.engine.QrCodes.encode(text) ?: return
        val dir = File(context.cacheDir, "browser_share").apply { mkdirs() }
        val file = File(dir, "qr-${System.currentTimeMillis()}.png")
        file.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".browser.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TEXT, text).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share QR code").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun openDownloaded(context: Context, task: com.kaivoflow.core.browser.DownloadTask) {
    val uri = task.contentUri?.let(Uri::parse) ?: return
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, task.mime ?: context.contentResolver.getType(uri) ?: "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun shareDownloaded(context: Context, task: com.kaivoflow.core.browser.DownloadTask) {
    val uri = task.contentUri?.let(Uri::parse) ?: return
    runCatching {
        val send = Intent(Intent.ACTION_SEND).setType(task.mime ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
