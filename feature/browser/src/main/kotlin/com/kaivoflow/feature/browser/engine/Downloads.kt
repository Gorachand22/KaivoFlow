package com.kaivoflow.feature.browser.engine

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.MediaKind
import com.kaivoflow.core.browser.MediaSniffer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/** A download the person confirmed, with everything needed to fetch it as the page would. */
data class DownloadJob(
    val url: String,
    val fileName: String,
    val kind: MediaKind,
    val userAgent: String?,
    val referer: String?,
    val cookies: String?,
    val mime: String?,
)

/**
 * Starts downloads. Phase 1 hands them to Android's DownloadManager (resumable, survives the app closing,
 * shows its own notification) with the page's cookies, user agent and referer, so files behind a login work.
 * The in-app multi-part engine replaces this later behind the same call.
 */
@Singleton
class DownloadStarter @Inject constructor(@ApplicationContext private val context: Context) {

    /** The folder path shown to people, e.g. "Download/KaivoFlow/Videos". */
    fun displayFolder(settings: BrowserSettings, kind: MediaKind): String =
        "Download/" + subPath(settings, kind)

    fun start(job: DownloadJob, settings: BrowserSettings): Result<Long> = runCatching {
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val name = MediaSniffer.sanitize(job.fileName)
        val request = DownloadManager.Request(Uri.parse(job.url)).apply {
            setTitle(name)
            setDescription("KaivoFlow browser")
            job.mime?.takeIf { it.contains('/') && !it.endsWith("/*") }?.let(::setMimeType)
            job.userAgent?.let { addRequestHeader("User-Agent", it) }
            job.referer?.let { addRequestHeader("Referer", it) }
            job.cookies?.takeIf { it.isNotBlank() }?.let { addRequestHeader("Cookie", it) }
            setNotificationVisibility(
                if (settings.notifyOnDownloadComplete) DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                else DownloadManager.Request.VISIBILITY_VISIBLE
            )
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, subPath(settings, job.kind) + "/" + name)
            if (settings.wifiOnlyDownloads) setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI)
            setAllowedOverMetered(!settings.wifiOnlyDownloads)
        }
        manager.enqueue(request)
    }

    /** Saves a blob the page produced (a generated file, an in-page export) straight to Downloads. */
    suspend fun saveDataUrl(dataUrl: String, fileName: String, mime: String, settings: BrowserSettings): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val comma = dataUrl.indexOf(',')
            require(comma > 0) { "Not a data URL" }
            val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
            val kind = MediaSniffer.kindOf(fileName, mime) ?: MediaKind.Other
            val name = MediaSniffer.sanitize(fileName.ifBlank { MediaSniffer.fileName("blob", mime = mime) })
            val relative = Environment.DIRECTORY_DOWNLOADS + "/" + subPath(settings, kind)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime.ifBlank { "application/octet-stream" })
                    put(MediaStore.Downloads.RELATIVE_PATH, relative)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create the file")
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Could not write the file")
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), subPath(settings, kind)).apply { mkdirs() }
                File(dir, name).writeBytes(bytes)
            }
            "$relative/$name"
        }
    }

    private fun subPath(settings: BrowserSettings, kind: MediaKind): String {
        val base = settings.downloadFolder.trim().trim('/').ifBlank { BrowserSettings.DEFAULT_DOWNLOAD_FOLDER }
            .removePrefix("Download/").removePrefix("Downloads/")
        return if (settings.sortByType) "$base/${kind.folder}" else base
    }
}

/** Asks the server how big a captured file is and what it is, without downloading it. */
object MediaProbe {
    data class Info(val size: Long?, val mime: String?, val contentDisposition: String?)

    /** Size, type and server name of [url]: a one-byte range request (works where HEAD is refused), redirects followed. */
    suspend fun probe(url: String, userAgent: String?, referer: String?, cookies: String?): Info? =
        probeFull(url, userAgent, referer, cookies)?.let { Info(it.size, it.mime, it.contentDisposition) }

    /** What the download editor shows: size, type, server name and whether the file can resume (HTTP 206). */
    data class Full(val size: Long?, val mime: String?, val contentDisposition: String?, val resumable: Boolean, val finalUrl: String)

    suspend fun probeFull(url: String, userAgent: String?, referer: String?, cookies: String?): Full? = withContext(Dispatchers.IO) {
        runCatching {
            val c = com.kaivoflow.feature.browser.download.Http.get(url, userAgent, referer, cookies, "bytes=0-0")
            try {
                if (c.responseCode !in 200..299) return@runCatching null
                val size = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: c.contentLengthLong.takeIf { it > 1 }
                Full(size, c.contentType?.substringBefore(';'), c.getHeaderField("Content-Disposition"), c.responseCode == 206, c.finalUrl)
            } finally { c.disconnect() }
        }.getOrNull()
    }
}
