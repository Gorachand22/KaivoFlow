package com.kaivoflow.feature.browser.download

import com.kaivoflow.feature.browser.download.DownloadEngine.Ema
import com.kaivoflow.feature.browser.download.DownloadEngine.RateLimiter
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.DownloadPart
import com.kaivoflow.core.browser.DownloadPlanner
import com.kaivoflow.core.browser.DownloadStatus
import com.kaivoflow.core.browser.DownloadTask
import com.kaivoflow.core.browser.HlsParser
import com.kaivoflow.core.browser.HlsQuality
import com.kaivoflow.core.browser.MediaKind
import com.kaivoflow.core.browser.MediaSniffer
import com.kaivoflow.core.browser.SpeedMeter
import com.kaivoflow.core.browser.StreamInfo
import com.kaivoflow.feature.browser.data.BrowserJson
import com.kaivoflow.feature.browser.data.BrowserSettingsStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

// HLS (m3u8) streams: playlists, segments, keys and joining.
// Part of DownloadEngine, kept in its own file. Extension functions: they work on the class itself.


internal suspend fun DownloadEngine.runStream(id: String) {
    var task = _tasks.value.first { it.id == id }
    val s = settings
    val tempDir = File(context.cacheDir, "hls/$id").apply { mkdirs() }

    // 1. Playlist → segments
    var playlistUrl = task.stream!!.playlistUrl
    var parsed = HlsParser.parse(fetchText(id, playlistUrl, task), playlistUrl)
    var variantLabel = task.stream!!.variantLabel
    if (parsed is HlsParser.Master) {
        val variant = (if (s.hlsVariant == HlsQuality.Smallest) parsed.variants.lastOrNull() else parsed.variants.firstOrNull()) ?: error("The stream has no playable variant")
        playlistUrl = variant.url
        variantLabel = variant.label
        parsed = HlsParser.parse(fetchText(id, playlistUrl, task), playlistUrl)
    }
    val media = parsed as? HlsParser.Media ?: error("Not a media playlist")
    if (media.segments.isEmpty()) error("The playlist is empty")
    val ext = HlsParser.outputExtension(media)
    val name = task.fileName.substringBeforeLast('.') + "." + ext
    task = task.copy(fileName = name, stream = StreamInfo(task.stream!!.playlistUrl, media.segments.size, countDone(tempDir, media.segments.size), variantLabel))
    update(id) { task.copy(status = DownloadStatus.Downloading) }

    // 2. Segments in parallel (already finished ones are kept from an earlier run)
    val keys = ConcurrentHashMap<String, ByteArray>()
    val next = AtomicLong(0)
    val doneBytes = AtomicLong(tempDir.listFiles()?.sumOf { it.length() } ?: 0)
    val meter = SpeedMeter().also { meters[id] = it }
    val limiter = RateLimiter(s.speedLimitKbps)
    coroutineScope {
        val reporter = launch {
            val speed = Ema()
            while (isActive) {
                delay(500)
                meter.add(System.currentTimeMillis(), doneBytes.get())
                _speeds.update { it + (id to speed.sample(doneBytes.get())) }
                val doneCount = countDone(tempDir, media.segments.size)
                update(id) { t -> t.copy(stream = t.stream?.copy(segmentsDone = doneCount), totalBytes = -1, parts = listOf(DownloadPart(0, 0, -1, doneBytes.get()))) }
                save()
            }
        }
        val workers = (0 until s.partsPerDownload.coerceIn(1, 16)).map {
            launch {
                while (isActive) {
                    val i = next.getAndIncrement().toInt()
                    if (i >= media.segments.size) break
                    val file = File(tempDir, "%06d.seg".format(i))
                    if (file.exists() && file.length() > 0) continue
                    val segment = media.segments[i]
                    var attempt = 0
                    while (true) {
                        try {
                            val bytes = fetchBytes(id, segment.url, task, segment.byteRange)
                            val plain = segment.key?.takeIf { it.method == "AES-128" && it.uri != null }?.let { key ->
                                val k = keys.getOrPut(key.uri!!) { fetchBytes(id, key.uri!!, task, null) }
                                decrypt(bytes, k, HlsParser.ivFor(segment))
                            } ?: bytes
                            val tmp = File(tempDir, "%06d.part".format(i))
                            tmp.writeBytes(plain)
                            tmp.renameTo(file)
                            doneBytes.addAndGet(plain.size.toLong())
                            limiter.consume(plain.size)
                            break
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            if (++attempt > s.retryLimit) throw e
                            delay(DownloadPlanner.backoffMs(attempt - 1))
                        }
                    }
                }
            }
        }
        workers.forEach { it.join() }
        reporter.cancel()
    }
    if (countDone(tempDir, media.segments.size) < media.segments.size) error("Some parts of the stream are missing")

    // 3. Join: init section (fMP4) first, then segments in order
    update(id) { it.copy(status = DownloadStatus.Merging) }
    if (ext == "ts" && s.streamsToMp4) {
        // Stream pieces (.ts) become one normal MP4 without re-encoding; if the phone cannot read them, the
        // plain .ts is saved instead so nothing is lost.
        val joined = File(tempDir, "joined.ts")
        joined.outputStream().buffered(1 shl 20).use { out -> for (i in media.segments.indices) File(tempDir, "%06d.seg".format(i)).inputStream().use { it.copyTo(out) } }
        val mp4 = File(tempDir, "out.mp4")
        val ok = runCatching { com.kaivoflow.feature.browser.media.MediaMux.join(context, listOf(com.kaivoflow.feature.browser.media.MediaMux.Source(joined.path)), mp4) }.isSuccess
        val source = if (ok) mp4 else joined
        val outName = if (ok) name.substringBeforeLast('.') + ".mp4" else name
        val (uri, path, actualName) = DownloadOutput.create(context, task.folder, outName, if (ok) "video/mp4" else "video/mp2t")
        update(id) { it.copy(contentUri = uri, filePath = path, fileName = actualName, mime = if (ok) "video/mp4" else "video/mp2t") }
        com.kaivoflow.feature.browser.media.MediaMux.copyOver(context, source, uri, path)
        val size = source.length()
        DownloadOutput.publish(context, uri)
        tempDir.deleteRecursively()
        update(id) {
            it.copy(status = DownloadStatus.Completed, finishedAt = System.currentTimeMillis(), totalBytes = size, parts = listOf(DownloadPart(0, 0, size - 1, size)), stream = it.stream?.copy(segmentsDone = media.segments.size))
        }
        DownloadNotifications.completed(context, _tasks.value.first { it.id == id })
        autoVerify(id)
        return
    }
    val (uri, path, actualName) = DownloadOutput.create(context, task.folder, name, if (ext == "mp4") "video/mp4" else "video/mp2t")
    update(id) { it.copy(contentUri = uri, filePath = path, fileName = actualName) }
    val output = DownloadOutput.open(context, uri, path)
    var position = 0L
    try {
        media.initUrl?.let { init ->
            val bytes = fetchBytes(id, init, task, null)
            output.write(position, bytes, bytes.size); position += bytes.size
        }
        val buffer = ByteArray(256 * 1024)
        for (i in media.segments.indices) {
            coroutineContext.ensureActive()
            File(tempDir, "%06d.seg".format(i)).inputStream().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(position, buffer, n); position += n
                }
            }
        }
    } finally {
        output.close()
    }
    DownloadOutput.publish(context, uri)
    tempDir.deleteRecursively()
    update(id) {
        it.copy(status = DownloadStatus.Completed, finishedAt = System.currentTimeMillis(), totalBytes = position, parts = listOf(DownloadPart(0, 0, position - 1, position)), stream = it.stream?.copy(segmentsDone = media.segments.size))
    }
    DownloadNotifications.completed(context, _tasks.value.first { it.id == id })
    autoVerify(id)
}


internal fun DownloadEngine.countDone(dir: File, total: Int): Int = (0 until total).count { File(dir, "%06d.seg".format(it)).let { f -> f.exists() && f.length() > 0 } }


internal fun DownloadEngine.fetchText(id: String, url: String, task: DownloadTask): String = String(fetchBytes(id, url, task, null))


internal fun DownloadEngine.fetchBytes(id: String, url: String, task: DownloadTask, range: LongRange?): ByteArray {
    val conn = open(id, url, task, range?.let { "bytes=${it.first}-${it.last}" })
    try {
        val code = conn.responseCode
        if (code !in 200..299) throw IOException("HTTP $code")
        return conn.inputStream.use { it.readBytes() }
    } finally {
        conn.disconnect()
        connections[id]?.remove(conn)
    }
}


internal fun DownloadEngine.decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    return cipher.doFinal(data)
}
