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

// Tab groups: make, change, close, copy and share groups of tabs.
// Part of BrowserViewModel, kept in its own file. Extension functions: they work on the class itself.


fun BrowserViewModel.groupTabs(tabIds: List<String>, name: String = "") {
    _tabs.update { it.createGroup(UUID.randomUUID().toString(), tabIds, name) }
}


fun BrowserViewModel.addTabToGroup(tabId: String, groupId: String) {
    val previous = _tabs.value.tabs.firstOrNull { it.id == tabId }?.groupId
    _tabs.update { it.addToGroup(tabId, groupId) }
    if (previous != null && previous != groupId && _tabs.value.groups.none { it.id == previous }) disableBrowserMcp(previous)
}

fun BrowserViewModel.removeTabFromGroup(tabId: String) {
    val previous = _tabs.value.tabs.firstOrNull { it.id == tabId }?.groupId
    _tabs.update { it.removeFromGroup(tabId) }
    if (previous != null && _tabs.value.groups.none { it.id == previous }) disableBrowserMcp(previous)
}

fun BrowserViewModel.renameGroup(groupId: String, name: String) = _tabs.update { it.renameGroup(groupId, name) }

fun BrowserViewModel.recolorGroup(groupId: String, color: com.kaivoflow.core.browser.TabGroupColor) = _tabs.update { it.recolorGroup(groupId, color) }

fun BrowserViewModel.ungroup(groupId: String) {
    disableBrowserMcp(groupId)
    _tabs.update { it.ungroup(groupId) }
}


fun BrowserViewModel.closeGroup(groupId: String) {
    val before = _tabs.value
    val group = before.group(groupId) ?: return
    val members = before.tabsIn(groupId)
    disableBrowserMcp(groupId)
    val (next, closed) = before.closeGroup(groupId)
    _tabs.value = next
    closed.forEach { engine.destroy(it) }
    _pages.update { it - closed.toSet() }
    _captures.update { it - closed.toSet() }
    _thumbs.update { it - closed.toSet() }
    if (_tabs.value.tabs.isEmpty()) newTab(incognito = false)
    // Closing a whole group is a big step: it can be undone (the pages load again when opened).
    emit(BrowserEvent.Message("Group \"${group.displayName(members)}\" closed", "Undo") {
        _tabs.update { s -> s.copy(tabs = s.tabs + members, groups = s.groups.filterNot { it.id == groupId } + group) }
    })
}


internal fun BrowserViewModel.groupLinks(groupId: String): List<Pair<String, String>> = _tabs.value.tabsIn(groupId).mapNotNull { t ->
    val url = _pages.value[t.id]?.url?.ifBlank { null } ?: t.url
    if (UrlResolver.isInternal(url)) null else ((_pages.value[t.id]?.title?.ifBlank { null } ?: t.title).ifBlank { url } to url)
}


/** Bookmarks every page of the group into a folder named after it. */
fun BrowserViewModel.bookmarkGroup(groupId: String) {
    val s = _tabs.value
    val folder = s.group(groupId)?.displayName(s.tabsIn(groupId)).orEmpty()
    val links = groupLinks(groupId)
    val now = System.currentTimeMillis()
    var added = 0
    libraryStore.updateLibrary { lib ->
        val fresh = links.filter { (_, url) -> !lib.isBookmarked(url) }.map { (title, url) -> com.kaivoflow.core.browser.Bookmark(url, title, folder = folder, addedAt = now) }
        added = fresh.size
        lib.copy(bookmarks = fresh + lib.bookmarks)
    }
    emit(BrowserEvent.Message(if (added == 0) "Already bookmarked" else "Bookmarked $added pages in \"$folder\""))
}


fun BrowserViewModel.copyGroupLinks(groupId: String) {
    val links = groupLinks(groupId)
    emit(BrowserEvent.Copy(links.joinToString("\n") { it.second }))
    emit(BrowserEvent.Message("${links.size} links copied"))
}


fun BrowserViewModel.shareGroup(groupId: String) {
    val links = groupLinks(groupId)
    if (links.isEmpty()) return
    val text = links.joinToString("\n\n") { (title, url) -> "$title\n$url" }
    emit(BrowserEvent.Launch(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share ${links.size} links")))
}


fun BrowserViewModel.sortGroup(groupId: String) = _tabs.update { it.sortGroup(groupId) }


/** Reloads the group's open pages (sleeping ones load fresh when opened anyway). */
fun BrowserViewModel.reloadGroup(groupId: String) {
    _tabs.value.tabsIn(groupId).forEach { engine.peek(it.id)?.reload() }
    emit(BrowserEvent.Message("Reloading the group"))
}


/** A copy of the group: the same pages in new tabs, in a new group of the same colour. */
fun BrowserViewModel.duplicateGroup(groupId: String) {
    val s = _tabs.value
    val g = s.group(groupId) ?: return
    val links = groupLinks(groupId)
    if (links.isEmpty()) return
    val ids = links.map { (_, url) -> newTab(url, select = false, incognito = g.incognito) }
    val newId = UUID.randomUUID().toString()
    _tabs.update { it.createGroup(newId, ids, if (g.name.isBlank()) "" else g.name + " (copy)").recolorGroup(newId, g.color) }
    emit(BrowserEvent.Message("Group copied: ${ids.size} tabs"))
}


/** Closes several tabs at once (the switcher's "Select tabs"). */
fun BrowserViewModel.closeTabs(ids: Collection<String>) {
    val set = ids.toSet()
    var s = _tabs.value
    set.forEach { s = s.close(it) }
    _tabs.value = s
    set.forEach { engine.destroy(it) }
    _pages.update { it - set }
    _captures.update { it - set }
    _thumbs.update { it - set }
    if (_tabs.value.tabs.isEmpty()) newTab(incognito = false)
    emit(BrowserEvent.Message("${set.size} tabs closed"))
}


fun BrowserViewModel.bookmarkTabs(ids: Collection<String>) {
    val now = System.currentTimeMillis()
    val links = ids.mapNotNull { id -> val t = _tabs.value.tabs.firstOrNull { it.id == id } ?: return@mapNotNull null; val url = _pages.value[id]?.url?.ifBlank { null } ?: t.url
        if (UrlResolver.isInternal(url)) null else ((_pages.value[id]?.title?.ifBlank { null } ?: t.title).ifBlank { url } to url) }
    libraryStore.updateLibrary { lib -> lib.copy(bookmarks = links.filter { !lib.isBookmarked(it.second) }.map { (t, u) -> com.kaivoflow.core.browser.Bookmark(u, t, addedAt = now) } + lib.bookmarks) }
    emit(BrowserEvent.Message("${links.size} pages bookmarked"))
}


fun BrowserViewModel.newTabInGroup(groupId: String) {
    val g = _tabs.value.group(groupId) ?: return
    val id = newTab(incognito = g.incognito)
    _tabs.update { it.addToGroup(id, groupId) }
}


/** Opens [url] in a new tab inside [groupId], or a new group when null. */
fun BrowserViewModel.openInGroup(url: String, groupId: String?) {
    dismissSheet()
    val id = newTab(url, select = false, afterCurrent = true)
    if (groupId != null) _tabs.update { it.addToGroup(id, groupId) }
    else {
        val current = currentId
        groupTabs(listOfNotNull(current, id))
    }
    emit(BrowserEvent.Message("Opened in tab group", "Show") { selectTab(id) })
}
