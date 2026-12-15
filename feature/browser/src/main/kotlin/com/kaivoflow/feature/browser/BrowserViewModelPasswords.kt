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

// Saved passwords: offer to save, fill and manage.
// Part of BrowserViewModel, kept in its own file. Extension functions: they work on the class itself.

fun BrowserViewModel.savePassword(host: String, username: String, password: String) {
    passwords.save(host, username, password)
    dismissSheet()
    emit(BrowserEvent.Message("Password saved for $host", "Passwords") { openSheet(BrowserSheet.Passwords) })
}


fun BrowserViewModel.neverSaveFor(host: String) {
    settingsStore.update { it.copy(neverSavePasswordSites = it.neverSavePasswordSites + host) }
    dismissSheet()
}


fun BrowserViewModel.dismissLoginChip() { _loginChip.value = null }


/** Asks for the screen lock first when the person wants that, then runs [action]. Unlocked for 5 minutes. */
fun BrowserViewModel.withUnlock(reason: String, action: () -> Unit) {
    if (!settings.value.lockPasswords || System.currentTimeMillis() < unlockedUntil) { action(); return }
    emit(BrowserEvent.Authenticate(reason) { ok -> if (ok) { unlockedUntil = System.currentTimeMillis() + 5 * 60_000; action() } })
}


fun BrowserViewModel.fillLogin(login: com.kaivoflow.core.browser.SavedLogin) {
    val chip = _loginChip.value
    val tabId = chip?.tabId ?: currentId ?: return
    withUnlock("Fill your password for ${login.host}") {
        engine.fillLogin(tabId, login, submit = settings.value.autoSubmitLogin) { r -> if (r?.contains("none") == true) emit(BrowserEvent.Message("No sign-in box found on this page")) }
        passwords.markUsed(login.id)
        _loginChip.value = null
    }
}


fun BrowserViewModel.suggestPassword() {
    val id = currentId ?: return
    val pw = com.kaivoflow.core.browser.LoginVault.generate()
    engine.evaluate(id, com.kaivoflow.feature.browser.engine.PrivacyScripts.fillNewPassword(pw)) { r ->
        val n = r?.trim('"')?.toIntOrNull() ?: 0
        if (n == 0) emit(BrowserEvent.Message("No password box on this page"))
        else { emit(BrowserEvent.Copy(pw)); emit(BrowserEvent.Message("Strong password filled and copied — it's saved when you sign up")) }
    }
    dismissSheet()
}

/** Breach check for the password manager, off the main thread. */
fun BrowserViewModel.checkLeaks(list: List<com.kaivoflow.core.browser.SavedLogin>, done: (Map<String, Int>) -> Unit) {
    viewModelScope.launch {
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { passwords.checkLeaks(list) }
        if (result.isEmpty() && list.isNotEmpty()) toast("Couldn't reach the breach service. Check your connection")
        done(result)
    }
}
