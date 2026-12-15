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

// Screenshots, QR codes and page backups.
// Part of BrowserViewModel, kept in its own file. Extension functions: they work on the class itself.


fun BrowserViewModel.screenshot() {
    dismissSheet()
    val id = currentId ?: return
    val bmp = engine.capture(id) ?: run { emit(BrowserEvent.Message("Nothing to capture yet")); return }
    val name = MediaSniffer.sanitize(currentPage()?.title?.ifBlank { null } ?: currentHost() ?: "page").take(60) + "-" + System.currentTimeMillis() + ".png"
    emit(BrowserEvent.SaveImage(bmp, name))
}


fun BrowserViewModel.showQr() {
    val page = currentPage()?.takeUnless { it.isStartPage } ?: return
    openSheet(BrowserSheet.Qr(page.url, page.title.ifBlank { currentHost().orEmpty() }))
}


fun BrowserViewModel.scanQr() { dismissSheet(); emit(BrowserEvent.ScanQr) }


fun BrowserViewModel.onQrScanned(text: String?) {
    if (text.isNullOrBlank()) { emit(BrowserEvent.Message("No QR code found — try again closer and steadier")); return }
    if (text.startsWith("http://") || text.startsWith("https://")) newTab(text, afterCurrent = true)
    else openSheet(BrowserSheet.QrResult(text))
}


fun BrowserViewModel.searchText(text: String) {
    dismissSheet()
    val tab = currentTab
    val engineChoice = if (tab?.incognito == true) settings.value.incognitoSearchEngine else settings.value.searchEngine
    newTab(UrlResolver.search(text, engineChoice, settings.value.customSearchUrl), afterCurrent = true)
}
