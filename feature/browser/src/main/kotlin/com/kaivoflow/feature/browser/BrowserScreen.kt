package com.kaivoflow.feature.browser

import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.kaivoflow.core.browser.CaptureFilter
import com.kaivoflow.core.browser.DarkPages
import com.kaivoflow.core.browser.UrlResolver
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.browser.ui.AddressBar
import com.kaivoflow.feature.browser.ui.BrowserDialog
import com.kaivoflow.feature.browser.ui.CapturedSheetContent
import com.kaivoflow.feature.browser.ui.ClearDataSheetContent
import com.kaivoflow.feature.browser.ui.DownloadSheetContent
import com.kaivoflow.feature.browser.ui.FindBar
import com.kaivoflow.feature.browser.ui.LibrarySheetContent
import com.kaivoflow.feature.browser.ui.LongPressSheetContent
import com.kaivoflow.feature.browser.ui.MenuActions
import com.kaivoflow.feature.browser.ui.MenuSheetContent
import com.kaivoflow.feature.browser.ui.PageProgress
import com.kaivoflow.feature.browser.ui.StartPage
import com.kaivoflow.feature.browser.ui.TabsSheetContent
import kotlinx.coroutines.launch

/**
 * The integrated browser. Opens straight onto the last tab (or a fresh start page) with no home screen of
 * its own; everything else (tabs, menu, captured files) slides up as sheets over the page.
 *
 * @param initialUrl optional page to open in a new tab, for example when another part of the app links here.
 */
@Composable
fun BrowserScreen(
    onExit: () -> Unit,
    onOpenSettings: () -> Unit,
    initialUrl: String? = null,
) {
    val viewModel: BrowserViewModel = hiltViewModel()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val colors = KaivoTheme.colors

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val popupAsk by viewModel.popupAsk.collectAsStateWithLifecycle()
    val otrAsk by viewModel.otrAsk.collectAsStateWithLifecycle()
    val hawk by viewModel.hawkStatus.collectAsStateWithLifecycle()
    val pages by viewModel.pages.collectAsStateWithLifecycle()
    val captures by viewModel.captures.collectAsStateWithLifecycle()
    val captureFilter by viewModel.captureFilter.collectAsStateWithLifecycle()
    val library by viewModel.library.collectAsStateWithLifecycle()
    val sheet by viewModel.sheet.collectAsStateWithLifecycle()
    val find by viewModel.find.collectAsStateWithLifecycle()
    val fullscreen by viewModel.fullscreen.collectAsStateWithLifecycle()
    val pulse by viewModel.capturePulse.collectAsStateWithLifecycle()
    val adRules by viewModel.adRuleCount.collectAsStateWithLifecycle()

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var focusRequest by remember { mutableIntStateOf(0) }
    var addressFocused by remember { mutableStateOf(false) }
    var resourcesMode by remember { mutableStateOf(false) }
    val maskTick by viewModel.maskTick.collectAsStateWithLifecycle()
    val downloadTasks by viewModel.downloadEngine.tasks.collectAsStateWithLifecycle()
    val downloadSpeeds by viewModel.downloadEngine.speeds.collectAsStateWithLifecycle()
    val loginChip by viewModel.loginChip.collectAsStateWithLifecycle()
    val floatingTab by com.kaivoflow.feature.browser.floating.FloatingBrowserService.floatingTab.collectAsStateWithLifecycle()
    var inPip by remember { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    var qrChooser by remember { mutableStateOf(false) }
    var copiedLink by remember { mutableStateOf(false) }
    var authCallback by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }

    // Attach the WebViews to this Activity while the browser is on screen. Done during composition, before any
    // WebView is created below, so new WebViews get the Activity's dark theme (WebView reads it at creation).
    remember(activity) {
        viewModel.engine.darkTheme = true
        activity?.let(viewModel.engine::attach)
        Unit
    }
    DisposableEffect(activity) {
        onDispose { viewModel.engine.detach() }
    }
    // Opened once per navigation entry, not again when coming back from Settings.
    var openedInitial by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(initialUrl) { if (!initialUrl.isNullOrBlank() && !openedInitial) { openedInitial = true; viewModel.openLinked(initialUrl); viewModel.claimRpaRecording(initialUrl) } }
    // Leaving the browser while recording for the RPA studio keeps what was recorded.
    val rpaRecording by viewModel.rpaRecording.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { viewModel.finishRpaRecording(true) } }
    // When the recording ends (Finish, Cancel, or the element was picked) the person goes back to the RPA studio.
    var hadRpaRecording by remember { mutableStateOf(false) }
    LaunchedEffect(rpaRecording == null) { if (rpaRecording != null) hadRpaRecording = true else if (hadRpaRecording) { hadRpaRecording = false; onExit() } }

    // Activity results: file uploads and runtime permissions asked by websites.
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uris: Array<Uri>? = if (result.resultCode != Activity.RESULT_OK) null else {
            data?.clipData?.let { clip -> Array(clip.itemCount) { clip.getItemAt(it).uri } } ?: data?.data?.let { arrayOf(it) }
        }
        viewModel.deliverFileChooserResult(uris)
    }
    // Screen lock before showing or filling passwords (phones older than Android 9).
    val keyguardLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        authCallback?.invoke(r.resultCode == Activity.RESULT_OK); authCallback = null
    }
    // QR from the camera (full-size photo) or from an image in the gallery; decoded on the phone.
    val scanFile = remember { java.io.File(context.cacheDir, "browser_scan/scan.jpg") }
    fun decodeQr(uri: Uri) {
        scope.launch {
            val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) } }.getOrNull()?.let(com.kaivoflow.feature.browser.engine.QrCodes::decode)
            }
            viewModel.onQrScanned(text)
        }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) decodeQr(Uri.fromFile(scanFile))
    }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let(::decodeQr) }
    var permissionCallback by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permissionCallback?.invoke(result.values.any { it })
        permissionCallback = null
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is BrowserEvent.Message -> scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val r = snackbar.showSnackbar(event.text, event.actionLabel, duration = if (event.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short)
                    if (r == SnackbarResult.ActionPerformed) event.action?.invoke()
                }
                is BrowserEvent.Launch -> try {
                    context.startActivity(event.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                    scope.launch { snackbar.showSnackbar("No app can open this") }
                } catch (_: SecurityException) {
                    scope.launch { snackbar.showSnackbar("That app can't be opened from here") }
                }
                is BrowserEvent.Copy -> (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", event.text))
                is BrowserEvent.FileChooser -> try { fileLauncher.launch(event.intent) } catch (_: ActivityNotFoundException) { viewModel.deliverFileChooserResult(null) }
                is BrowserEvent.RuntimePermissions -> {
                    val missing = event.permissions.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
                    if (missing.isEmpty()) event.onResult(true) else { permissionCallback = event.onResult; permissionLauncher.launch(missing.toTypedArray()) }
                }
                BrowserEvent.Exit -> onExit()
                is BrowserEvent.ShareFile -> runCatching {
                    val send = Intent(Intent.ACTION_SEND).setType(event.mime).putExtra(Intent.EXTRA_STREAM, event.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                is BrowserEvent.PinShortcut -> pinShortcut(context, event.url, event.title)
                is BrowserEvent.Authenticate -> authenticate(context, event.reason, { intent -> authCallback = event.onResult; keyguardLauncher.launch(intent) }, event.onResult)
                BrowserEvent.ScanQr -> qrChooser = true
                is BrowserEvent.SaveImage -> scope.launch {
                    val where = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { saveScreenshot(context, event.bitmap, event.name) }
                    if (where != null) {
                        val r = snackbar.showSnackbar("Screenshot saved to Pictures/KaivoFlow", "Share", duration = SnackbarDuration.Long)
                        if (r == SnackbarResult.ActionPerformed) runCatching {
                            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, where).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    } else snackbar.showSnackbar("Couldn't save the screenshot")
                }
                is BrowserEvent.ShareText -> runCatching {
                    val dir = java.io.File(context.cacheDir, "browser_share").apply { mkdirs() }
                    val file = java.io.File(dir, event.fileName).apply { writeText(event.text) }
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".browser.files", file)
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(event.mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Save or send").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                BrowserEvent.FloatWindow -> viewModel.floatableTab()?.let { id ->
                    if (com.kaivoflow.feature.browser.floating.FloatingBrowserService.canFloat(context)) {
                        com.kaivoflow.feature.browser.floating.FloatingBrowserService.start(context, id)
                        activity?.moveTaskToBack(true)
                    } else {
                        scope.launch { snackbar.showSnackbar("Allow \"Display over other apps\" for KaivoFlow, then try again") }
                        runCatching { context.startActivity(com.kaivoflow.feature.browser.floating.FloatingBrowserService.overlaySettings(context)) }
                    }
                }
                is BrowserEvent.EnterPip -> activity?.let { a -> runCatching { a.enterPictureInPictureMode(pipParams(context, event.ratio, autoEnter = false)) } }
            }
        }
    }
    remember(viewModel) {
        viewModel.mediaNotifier = { title, site, playing -> com.kaivoflow.feature.browser.media.MediaPlaybackService.start(context.applicationContext, title, site, playing) }
        viewModel.shareDir = java.io.File(context.cacheDir, "browser_share")
        viewModel.shareProvider = { file -> runCatching { androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".browser.files", file) }.getOrNull() }
        Unit
    }

    BackHandler { if (!viewModel.onBack()) onExit() }

    // Picture-in-picture: follow the window, offer play/pause and ±10 s buttons, and pop out by itself when the
    // person leaves the app during a full-screen video.
    DisposableEffect(activity) {
        val ca = activity as? androidx.activity.ComponentActivity
        val pipListener = androidx.core.util.Consumer<androidx.core.app.PictureInPictureModeChangedInfo> { info ->
            inPip = info.isInPictureInPictureMode
            viewModel.onPipChanged(inPip)
        }
        val leaveListener = Runnable {
            // Home never opens the floating window by itself: only the menu's "Float" does.
            if (android.os.Build.VERSION.SDK_INT < 31 && viewModel.fullscreen.value != null && viewModel.settings.value.autoPictureInPicture) {
                runCatching { activity?.enterPictureInPictureMode(pipParams(context, 16f / 9, autoEnter = false)) }
            }
        }
        ca?.addOnPictureInPictureModeChangedListener(pipListener)
        ca?.addOnUserLeaveHintListener(leaveListener)
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { i.getStringExtra(PIP_EXTRA)?.let(viewModel::mediaCommand) }
        }
        ContextCompat.registerReceiver(context, receiver, android.content.IntentFilter(PIP_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            ca?.removeOnPictureInPictureModeChangedListener(pipListener)
            ca?.removeOnUserLeaveHintListener(leaveListener)
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
    LaunchedEffect(fullscreen != null, settings.autoPictureInPicture) {
        if (android.os.Build.VERSION.SDK_INT >= 31) activity?.let { a ->
            runCatching { a.setPictureInPictureParams(pipParams(context, 16f / 9, autoEnter = fullscreen != null && settings.autoPictureInPicture)) }
        }
        if (fullscreen != null) viewModel.engine.mediaTab = tabs.selectedId
    }
    // Leaving the app: pause the page's media, or keep it playing with a media notification (background play).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // Time spent per site for the dashboard: counted only while the browser is on screen.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) { kotlinx.coroutines.delay(5_000); viewModel.tickTimeOnSite(5) }
        }
    }
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> viewModel.onAppBackground(activity?.isInPictureInPictureMode == true)
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    com.kaivoflow.feature.browser.floating.FloatingBrowserService.stop(context)
                    if (!viewModel.settings.value.backgroundPlay) com.kaivoflow.feature.browser.media.MediaPlaybackService.stop(context)
                    copiedLink = viewModel.settings.value.suggestCopiedLink && recentLinkCopied(context)
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    if (qrChooser) {
        BrowserDialog(
            "Scan a QR code", "Take a photo of the code, or pick a picture that has one.",
            confirm = "Camera", dismiss = "From gallery",
            onConfirm = {
                qrChooser = false
                val ask = BrowserEvent.RuntimePermissions(listOf(android.Manifest.permission.CAMERA)) { ok ->
                    if (ok) runCatching {
                        scanFile.parentFile?.mkdirs()
                        cameraLauncher.launch(androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".browser.files", scanFile))
                    } else viewModel.toast("Camera permission is needed to scan")
                }
                val missing = ask.permissions.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
                if (missing.isEmpty()) ask.onResult(true) else { permissionCallback = ask.onResult; permissionLauncher.launch(missing.toTypedArray()) }
            },
            onDismiss = { qrChooser = false; runCatching { galleryLauncher.launch("image/*") } },
        )
    }

    // Fullscreen video hides the system bars.
    val window = activity?.window
    LaunchedEffect(fullscreen != null, settings.fullscreenBrowsing) {
        if (window == null) return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (fullscreen != null || settings.fullscreenBrowsing) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(if (fullscreen != null) WindowInsetsCompat.Type.systemBars() else WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(window) {
        onDispose { window?.let { WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars()) } }
    }

    val current = tabs.selected
    val page = current?.let { pages[it.id] } ?: PageState()
    val incognito = current?.incognito == true
    val captureList = current?.let { captures[it.id] }
    val captureCount = captureList?.count ?: 0

    Box(Modifier.fillMaxSize().background(colors.canvasVoid)) {
        Column(
            Modifier
                .fillMaxSize()
                .then(if (settings.fullscreenBrowsing) Modifier else Modifier.statusBarsPadding())
                .navigationBarsPadding()
                .imePadding(),
        ) {
            val bar: @Composable () -> Unit = {
                AddressBar(
                    page = page,
                    tabCount = if (incognito) tabs.incognitoCount else tabs.normalCount,
                    incognito = incognito,
                    captureCount = captureCount,
                    capturePulse = pulse,
                    pulseEnabled = settings.showCaptureBadgeAnimation,
                    selectOnFocus = settings.selectUrlOnFocus,
                    swipeToSwitch = settings.swipeAddressBarToSwitchTabs,
                    focusRequest = focusRequest,
                    suggest = { q -> if (incognito) emptyList() else library.suggest(q) },
                    onSubmit = viewModel::navigate,
                    onOpenTabs = { viewModel.openSheet(BrowserSheet.Tabs) },
                    onNewTab = { viewModel.newTab() },
                    onOpenCaptured = { resourcesMode = false; viewModel.openSheet(BrowserSheet.Captured) },
                    onOpenMenu = { viewModel.openSheet(BrowserSheet.Menu) },
                    onReloadOrStop = viewModel::reloadOrStop,
                    onSwipeTab = viewModel::switchNeighbour,
                    onFocusChange = { addressFocused = it },
                    onOpenSite = viewModel::openSitePanel,
                )
            }
            if (!settings.bottomAddressBar && !inPip) {
                bar()
                PageProgress(page.progress, page.loading, incognito)
            }

            val splitId by viewModel.split.collectAsStateWithLifecycle()
            val splitTab = splitId?.let { id -> tabs.tabs.firstOrNull { it.id == id } }?.takeIf { it.id != current?.id && !inPip }
            LaunchedEffect(splitId, splitTab) { if (splitId != null && splitTab == null && tabs.tabs.none { it.id == splitId }) viewModel.closeSplit() }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    targetState = current?.id to page.isStartPage,
                    transitionSpec = { (fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.98f)) togetherWith fadeOut(tween(140)) },
                    label = "page",
                ) { (tabId, start) ->
                    val tab = tabs.tabs.firstOrNull { it.id == tabId }
                    when {
                        tab == null -> Box(Modifier.fillMaxSize())
                        start -> StartPage(
                            library = library,
                            incognito = tab.incognito,
                            blockedAdsRules = if (settings.blockAds) adRules else 0,
                            monitor = rememberMonitorData(viewModel, tabs, library),
                            actions = remember(tab.id) {
                                com.kaivoflow.feature.browser.ui.StartPageActions(
                                    onSearchTap = { focusRequest++ },
                                    onOpen = { url -> viewModel.openIn(tab.id, url) },
                                    onOpenInNewTab = { url -> viewModel.newTab(url, select = false, afterCurrent = true) },
                                    onRemoveShortcut = viewModel::removeShortcut,
                                    onRemoveRecent = viewModel::removeHistory,
                                    onCopy = { url -> viewModel.copyText(url) },
                                    onOpenTabs = { viewModel.openSheet(BrowserSheet.Tabs) },
                                    onOpenDownloads = { viewModel.openSheet(BrowserSheet.Downloads) },
                                    onOpenHistory = { viewModel.openSheet(BrowserSheet.Library(showHistory = true)) },
                                    onFreeMemory = viewModel::freeUpMemory,
                                    onOpenReadLater = { r -> viewModel.openReadLater(context, r.url, r.archive) },
                                    onAllReadLater = { viewModel.openSheet(BrowserSheet.Library(showHistory = false, readLater = true)) },
                                )
                            },
                            readLater = viewModel.readLaterList.collectAsStateWithLifecycle().value,
                        )
                        // While the tab floats over other apps its page lives there; it comes back here when the window closes.
                        floatingTab == tab.id -> Box(Modifier.fillMaxSize().background(colors.canvasVoid))
                        else -> key(tab.id, floatingTab) { WebViewHost(viewModel, tab) }
                    }
                }
                // The RPA studio picking one element in this page.
                rpaRecording?.takeIf { !inPip && it.pickOnly }?.let { com.kaivoflow.feature.browser.ui.RpaPickBar(viewModel, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)) }
                // Saved logins for this page's sign-in form.
                loginChip?.takeIf { it.tabId == current?.id && !inPip && !page.isStartPage }?.let { chip ->
                    com.kaivoflow.feature.browser.ui.LoginChipBar(chip, viewModel::fillLogin, viewModel::dismissLoginChip, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp))
                }
                // Request-OTR: a sensitive site, asked about before it opens in a normal tab.
                otrAsk?.takeIf { !inPip && it.tabId == current?.id }?.let { ask ->
                    com.kaivoflow.feature.browser.ui.OtrBar(ask.url, viewModel::answerOtr, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp))
                }
                // 1DM+-style question when a page opens a window or jumps elsewhere; 🦅 Hawk's recording bar.
                popupAsk?.takeIf { !inPip }?.let { ask ->
                    com.kaivoflow.feature.browser.ui.PopupAskBar(
                        ask, onAnswer = viewModel::answerPopup, onPreview = viewModel::previewPopup,
                        onSettings = { viewModel.answerPopup(false); onOpenSettings() },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                    )
                }
                hawk[current?.id]?.takeIf { !inPip && popupAsk == null }?.let { st ->
                    com.kaivoflow.feature.browser.ui.HawkBar(
                        st, settings.hawkSpeed, onStop = viewModel::hawkStop, onCancel = viewModel::hawkCancel, onSpeed = viewModel::setHawkSpeed, onClose = viewModel::hawkDismiss,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                    )
                }
                com.kaivoflow.feature.browser.ui.CopiedLinkChip(
                    visible = copiedLink && page.isStartPage && !inPip,
                    onOpen = {
                        copiedLink = false
                        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                        clip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(viewModel::navigate)
                    },
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
                )
                // Tapping outside the address bar while it is focused dims the page, like a modal.
                androidx.compose.animation.AnimatedVisibility(visible = addressFocused, enter = fadeIn(), exit = fadeOut()) {
                    Box(Modifier.fillMaxSize().background(colors.canvasVoid.copy(alpha = 0.55f)))
                }
            }
            // Split screen: a second live page under this one; the divider moves the address bar or closes it.
            if (splitTab != null && fullscreen == null) {
                val splitPage = pages[splitTab.id]
                com.kaivoflow.feature.browser.ui.SplitDivider(
                    title = splitPage?.title?.ifBlank { null } ?: UrlResolver.hostOf(splitPage?.url) ?: "New tab",
                    onSwap = viewModel::swapSplit,
                    onClose = viewModel::closeSplit,
                )
                Box(Modifier.weight(1f).fillMaxWidth()) { key(splitTab.id) { WebViewHost(viewModel, splitTab) } }
            }

            // The showing tab's group, as a bar of its tabs (Chrome's tab-group bar).
            val barGroup = current?.groupId?.let(tabs::group)
            if (!inPip && fullscreen == null) AnimatedVisibility(barGroup != null && !addressFocused, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                val g = barGroup ?: return@AnimatedVisibility
                com.kaivoflow.feature.browser.ui.TabGroupBar(
                    group = g,
                    members = tabs.tabsIn(g.id),
                    selectedId = current?.id,
                    pages = pages,
                    onSelect = viewModel::selectTab,
                    onClose = viewModel::closeTab,
                    onNew = { viewModel.newTabInGroup(g.id) },
                    onShowAll = { viewModel.openGroupInSwitcher(g.id) },
                    onMove = viewModel::reorderTab,
                )
            }
            if (!inPip) AnimatedVisibility(find != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                find?.let { FindBar(it, viewModel::find, viewModel::findNext, viewModel::closeFind) }
            }
            if (settings.bottomAddressBar && !inPip) {
                PageProgress(page.progress, page.loading, incognito)
                bar()
            }
        }

        // Fullscreen video
        fullscreen?.let { (view, _) ->
            AndroidView(
                factory = { ctx -> FrameLayout(ctx).apply { setBackgroundColor(android.graphics.Color.BLACK) } },
                update = { frame ->
                    if (view.parent !== frame) {
                        (view.parent as? ViewGroup)?.removeView(view)
                        frame.removeAllViews()
                        frame.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                },
                onRelease = { frame -> frame.removeAllViews() },
                modifier = Modifier.fillMaxSize(),
            )
            if (!inPip) com.kaivoflow.feature.browser.ui.VideoOverlay(
                gestures = settings.videoGestures,
                seekSeconds = settings.seekSeconds.coerceIn(5, 60),
                onPip = viewModel::requestPip,
                onCommand = { js, cb -> viewModel.videoCommand(js, cb) },
                onDownload = viewModel::downloadCurrentVideo,
                onHawk = viewModel::hawkStart,
                onRotate = {
                    activity?.let { a ->
                        a.requestedOrientation = if (a.requestedOrientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                },
                onExit = viewModel::onHideFullscreen,
            )
            // Hawk recording from inside the fullscreen player: its bar shows over the video, above the seek bar.
            hawk[current?.id]?.takeIf { !inPip }?.let { st ->
                com.kaivoflow.feature.browser.ui.HawkBar(
                    st, settings.hawkSpeed, onStop = viewModel::hawkStop, onCancel = viewModel::hawkCancel, onSpeed = viewModel::setHawkSpeed, onClose = viewModel::hawkDismiss,
                    modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 560.dp).navigationBarsPadding().padding(bottom = 64.dp),
                )
            }
        }
        LaunchedEffect(fullscreen == null) {
            if (fullscreen == null) activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (settings.bottomAddressBar) 64.dp else 8.dp)) { data ->
            Snackbar(
                data,
                containerColor = colors.surfaceElevated,
                contentColor = colors.inkPrimary,
                actionColor = colors.royalGold,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            )
        }
    }

    // Sheets & dialogs
    BrowserSheets(
        viewModel = viewModel,
        sheet = sheet,
        page = page,
        incognito = incognito,
        captureCount = captureCount,
        captureItems = captureList?.filter(captureFilter).orEmpty(),
        captureTotal = captureCount,
        captureFilter = captureFilter,
        resourcesMode = resourcesMode,
        onResourcesMode = { resourcesMode = it },
        onOpenSettings = onOpenSettings,
        context = context,
    )
}

/** The home page monitor's readings: collected only while the home page is on screen. */
@Composable
private fun rememberMonitorData(viewModel: BrowserViewModel, tabs: com.kaivoflow.core.browser.TabsState, library: com.kaivoflow.core.browser.BrowserLibrary): com.kaivoflow.feature.browser.ui.MonitorData {
    val flow = remember { viewModel.monitor }
    val live by flow.collectAsStateWithLifecycle(com.kaivoflow.feature.browser.monitor.MonitorSnapshot())
    val alive by viewModel.pagesAlive.collectAsStateWithLifecycle()
    val tasks by viewModel.downloadEngine.tasks.collectAsStateWithLifecycle()
    val speeds by viewModel.downloadEngine.speeds.collectAsStateWithLifecycle()
    // The week, counted by the history database (all of it, not only what is kept in memory).
    val weekFlow = remember { viewModel.weekUse }
    val week by weekFlow.collectAsStateWithLifecycle(BrowserViewModel.WeekUse())
    val running = tasks.count { it.status == com.kaivoflow.core.browser.DownloadStatus.Downloading || it.status == com.kaivoflow.core.browser.DownloadStatus.Connecting || it.status == com.kaivoflow.core.browser.DownloadStatus.Merging }
    val waiting = tasks.count { it.status == com.kaivoflow.core.browser.DownloadStatus.Queued }
    return com.kaivoflow.feature.browser.ui.MonitorData(
        live = live,
        tabs = tabs.normalCount + tabs.incognitoCount,
        privateTabs = tabs.incognitoCount,
        awake = alive.live,
        asleep = alive.sleeping,
        downloading = running,
        waiting = waiting,
        downloadBps = speeds.values.sum(),
        sitesToday = week.sitesToday,
        pagesWeek = week.pages,
        topSites = week.topSites,
    )
}

@Composable
private fun WebViewHost(viewModel: BrowserViewModel, tab: com.kaivoflow.core.browser.BrowserTab) {
    // Read here so a replaced WebView (after its page crashed) is attached again.
    val epoch by viewModel.engine.viewEpoch.collectAsStateWithLifecycle()
    AndroidView(
        factory = { ctx -> FrameLayout(ctx) },
        update = { frame ->
            epoch.let { }
            val web = viewModel.engine.obtain(tab)
            if (web.parent !== frame) {
                (web.parent as? ViewGroup)?.removeView(web)
                frame.removeAllViews()
                frame.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        },
        // Keep the WebView alive in the engine; only take it out of this container.
        onRelease = { frame -> frame.removeAllViews() },
        modifier = Modifier.fillMaxSize(),
    )
}

internal fun copyText(context: Context, text: String) {
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", text))
}

internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}


/** Puts a shortcut to [url] on the home screen; tapping it opens the page in the browser. */
internal fun pinShortcut(context: Context, url: String, title: String) {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    val intent = launch.setAction(Intent.ACTION_VIEW).putExtra(BrowserLinks.EXTRA_URL, url).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
    val shortcut = androidx.core.content.pm.ShortcutInfoCompat.Builder(context, "browser-" + url.hashCode())
        .setShortLabel(title.take(24).ifBlank { "Page" })
        .setLongLabel(title.take(60).ifBlank { url })
        .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(context, context.applicationInfo.icon))
        .setIntent(intent)
        .build()
    runCatching { androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(context, shortcut, null) }
}

private const val PIP_ACTION = "com.kaivoflow.browser.PIP_MEDIA"
private const val PIP_EXTRA = "cmd"

/** Picture-in-picture window settings: shape of the video and back / play-pause / forward buttons. */
internal fun pipParams(context: Context, ratio: Float, autoEnter: Boolean): android.app.PictureInPictureParams {
    val r = ratio.takeIf { it.isFinite() && it > 0 }?.coerceIn(1 / 2.39f, 2.39f) ?: (16f / 9)
    fun action(icon: Int, title: String, cmd: String, code: Int) = android.app.RemoteAction(
        android.graphics.drawable.Icon.createWithResource(context, icon), title, title,
        android.app.PendingIntent.getBroadcast(context, code, Intent(PIP_ACTION).setPackage(context.packageName).putExtra(PIP_EXTRA, cmd), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT),
    )
    val b = android.app.PictureInPictureParams.Builder()
        .setAspectRatio(android.util.Rational((r * 1000).toInt(), 1000))
        .setActions(listOf(
            action(android.R.drawable.ic_media_rew, "Back 10 s", "back", 61),
            action(android.R.drawable.ic_media_play, "Play or pause", "toggle", 62),
            action(android.R.drawable.ic_media_ff, "Forward 10 s", "forward", 63),
        ))
    if (android.os.Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(autoEnter).setSeamlessResizeEnabled(true)
    return b.build()
}

/** Asks for the phone's screen lock (fingerprint, face, PIN). No screen lock set: nothing to ask. */
internal fun authenticate(context: Context, reason: String, launchKeyguard: (Intent) -> Unit, onResult: (Boolean) -> Unit) {
    val km = context.getSystemService(android.app.KeyguardManager::class.java)
    if (km == null || !km.isDeviceSecure) { onResult(true); return }
    val activity = context.findActivity()
    if (android.os.Build.VERSION.SDK_INT >= 30 && activity != null) {
        val prompt = android.hardware.biometrics.BiometricPrompt.Builder(activity)
            .setTitle("Unlock passwords")
            .setSubtitle(reason)
            .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK or android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build()
        val started = runCatching {
            prompt.authenticate(android.os.CancellationSignal(), ContextCompat.getMainExecutor(context), object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) = onResult(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = onResult(false)
            })
        }.isSuccess
        // No biometric prompt on this phone: fall back to the PIN / pattern screen.
        @Suppress("DEPRECATION")
        if (!started) km.createConfirmDeviceCredentialIntent("Unlock passwords", reason)?.let(launchKeyguard) ?: onResult(false)
    } else {
        @Suppress("DEPRECATION")
        val intent = km.createConfirmDeviceCredentialIntent("Unlock passwords", reason)
        if (intent != null) launchKeyguard(intent) else onResult(true)
    }
}

/** A link was copied in the last few minutes (reads only the clip's description, so no "pasted" notice). */
internal fun recentLinkCopied(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val d = cm.primaryClipDescription ?: return false
    val fresh = System.currentTimeMillis() - d.timestamp < 3 * 60_000
    fresh && (d.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_PLAIN) || d.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_URILIST))
}.getOrDefault(false)

/** Saves a screenshot to Pictures/KaivoFlow and returns its content URI. */
internal fun saveScreenshot(context: Context, bitmap: android.graphics.Bitmap, name: String): Uri? = runCatching {
    if (android.os.Build.VERSION.SDK_INT >= 29) {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/KaivoFlow")
        }
        val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)?.use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        uri
    } else {
        @Suppress("DEPRECATION")
        val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES), "KaivoFlow").apply { mkdirs() }
        val file = java.io.File(dir, name)
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".browser.files", file)
    }
}.getOrNull()

/** How other parts of the app (and home-screen shortcuts) open a page in the browser. */
object BrowserLinks {
    const val EXTRA_URL = "com.kaivoflow.browser.URL"
}