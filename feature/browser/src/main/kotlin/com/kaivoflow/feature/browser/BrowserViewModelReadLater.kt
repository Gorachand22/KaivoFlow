package com.kaivoflow.feature.browser

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.viewModelScope
import com.kaivoflow.core.browser.UrlResolver
import kotlinx.coroutines.launch
import java.io.File

// Read later: a reading list with an offline copy of every page, so it opens without a network too.
// Part of BrowserViewModel, kept in its own file. Extension functions: they work on the class itself.

/** Adds the page on screen to the reading list and saves an offline copy of it. */
fun BrowserViewModel.readLater(filesDir: File) {
    val id = currentId ?: return
    val page = currentPage()?.takeUnless { it.isStartPage || !it.url.startsWith("http") } ?: return
    if (currentTab?.incognito == true) { emit(BrowserEvent.Message("Private pages are not added to Read later")); return }
    dismissSheet()
    val url = page.url
    viewModelScope.launch {
        libraryStore.addReadLater(url, page.title, System.currentTimeMillis())
        emit(BrowserEvent.Message("Added to Read later", "Open list") { openSheet(BrowserSheet.Library(showHistory = false, readLater = true)) })
        val dir = File(filesDir, "browser/readlater").apply { mkdirs() }
        val file = File(dir, Integer.toHexString(url.hashCode()) + "-" + System.currentTimeMillis() + ".mht")
        engine.peek(id)?.saveWebArchive(file.absolutePath, false) { path ->
            viewModelScope.launch { libraryStore.setReadLaterArchive(url, path) }
        }
    }
}

/** Opens a reading-list page: the live page when online, else its offline copy. Marks it read. */
fun BrowserViewModel.openReadLater(context: Context, url: String, archive: String?) {
    val tabId = currentId ?: return
    libraryStore.setRead(url, true)
    val online = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(true)
    val offline = archive?.let(::File)?.takeIf { it.exists() }
    if (!online && offline != null) {
        openIn(tabId, "file://" + offline.absolutePath)
        emit(BrowserEvent.Message("No network: showing the copy saved on your phone"))
    } else openIn(tabId, url)
}

fun BrowserViewModel.setReadLaterRead(url: String, read: Boolean) = libraryStore.setRead(url, read)
fun BrowserViewModel.removeReadLater(url: String) = libraryStore.removeReadLater(url)
val BrowserViewModel.readLaterList get() = libraryStore.readLater

internal fun readLaterHost(url: String) = UrlResolver.hostOf(url)?.removePrefix("www.").orEmpty()
