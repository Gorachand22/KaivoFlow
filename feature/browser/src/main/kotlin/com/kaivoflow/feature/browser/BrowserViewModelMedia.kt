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

// Video, background play and picture-in-picture.
// Part of BrowserViewModel, kept in its own file. Extension functions: they work on the class itself.


/** The app went to the background: without background play, the page's media pauses like in other browsers. */
fun BrowserViewModel.onAppBackground(inPip: Boolean) {
    if (inPip || settings.value.backgroundPlay || com.kaivoflow.feature.browser.floating.FloatingBrowserService.floatingTab.value != null) return
    engine.pauseAllMedia()
}


fun BrowserViewModel.toggleBackgroundPlay() {
    val on = !settings.value.backgroundPlay
    settingsStore.update { it.copy(backgroundPlay = on) }
    emit(BrowserEvent.Message(if (on) "Background play on: videos and music keep playing when you leave the app" else "Background play off"))
    currentId?.let { id -> viewModelScope.launch { kotlinx.coroutines.delay(100); engine.peek(id)?.reload() } }
}


/** Picture-in-picture: the full-screen video, or the page's main video stretched over the page. */
fun BrowserViewModel.requestPip() {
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


fun BrowserViewModel.onPipChanged(inPip: Boolean) {
    if (!inPip && _pipFill.value) {
        _pipFill.value = false
        currentId?.let { engine.evaluate(it, com.kaivoflow.feature.browser.engine.PrivacyScripts.VIDEO_FILL_OFF) }
    }
}


fun BrowserViewModel.mediaCommand(command: String) { (engine.mediaTab ?: currentId)?.let { engine.evaluate(it, com.kaivoflow.feature.browser.engine.PrivacyScripts.media(command)) } }
