package com.kaivoflow.feature.browser

import android.webkit.CookieManager
import androidx.lifecycle.viewModelScope
import com.kaivoflow.feature.browser.torrent.TorrentAdd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Torrents: magnet links and .torrent files go to the Torrent plugin (libtorrent).
// Part of BrowserViewModel, kept in its own file. Extension functions: they work on the class itself.

/** A link the Torrent plugin takes: a magnet link. */
internal fun isMagnet(url: String) = url.trim().startsWith("magnet:", ignoreCase = true)

/** A .torrent file, by its name or type. */
internal fun isTorrentFile(name: String, mime: String?) =
    name.endsWith(".torrent", true) || mime.equals("application/x-bittorrent", true)

fun BrowserViewModel.addMagnet(uri: String) {
    viewModelScope.launch { report(torrents.addMagnet(uri.trim())) }
}

/** Fetches a .torrent file the page offered (with the page's cookies) and starts it. */
internal fun BrowserViewModel.addTorrentFromUrl(url: String, userAgent: String?, referer: String?) {
    viewModelScope.launch {
        val bytes = withContext(Dispatchers.IO) {
            runCatching {
                val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                val c = com.kaivoflow.feature.browser.download.Http.get(url, userAgent, referer, cookies, null)
                try {
                    if (c.responseCode !in 200..299) null
                    // A .torrent is small; anything huge is not one.
                    else c.inputStream.use { input -> input.readNBytes(16 * 1024 * 1024) }
                } finally { c.disconnect() }
            }.getOrNull()
        }
        if (bytes == null || bytes.isEmpty()) { toast("Couldn't get the .torrent file"); return@launch }
        report(torrents.addTorrentFile(bytes))
    }
}

private fun BrowserViewModel.report(result: TorrentAdd) {
    when (result) {
        is TorrentAdd.Added -> emit(BrowserEvent.Message("Torrent started: ${result.name}", "Torrents") { openSheet(BrowserSheet.Torrents) })
        is TorrentAdd.Already -> emit(BrowserEvent.Message("Already in Torrents: ${result.name}", "Torrents") { openSheet(BrowserSheet.Torrents) })
        TorrentAdd.NeedsPlugin -> emit(BrowserEvent.Message("Magnet and .torrent links need the Torrent plugin (about 7 MB)", "Install") { openSheet(BrowserSheet.Plugins) })
        is TorrentAdd.Failed -> toast(result.why)
    }
}
