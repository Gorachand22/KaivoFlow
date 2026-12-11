package com.kaivoflow.feature.browser.download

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

/** What the browser hands the engine when the person confirms a download. */
data class NewDownload(
    val url: String,
    val fileName: String,
    val kind: MediaKind,
    val mime: String?,
    val referer: String?,
    val userAgent: String?,
    val cookies: String?,
    val pageUrl: String?,
    val isStream: Boolean = false,
    val sizeHint: Long? = null,
    /** Epoch ms to start at; 0 = now. */
    val scheduledAt: Long = 0,
    val wifiOnly: Boolean = false,
    /** Connections for this file; null = the setting (or the site's limit). */
    val maxParts: Int? = null,
    val expectedChecksum: String? = null,
    val startPaused: Boolean = false,
    /** Folder under Download/ for this file (site scripts choose their own); null = by type. */
    val folder: String? = null,
)

/**
 * KaivoFlow's own download engine.
 *
 *  - Multi-part: a resumable file is fetched over up to 32 connections at once, each writing its own range.
 *  - Smart split: a connection that finishes early takes half of the slowest remaining part.
 *  - Resume: every part's progress is saved, so a pause, a lost network or an app restart continues from
 *    the byte it reached. Parts retry with back-off before the download is marked failed.
 *  - HLS: .m3u8 streams are downloaded segment by segment (in parallel, AES-128 decrypted) and joined.
 *  - Queue: at most N downloads run at once; the rest wait their turn.
 *
 * A foreground service keeps it alive while anything is downloading.
 */
@Singleton
class DownloadEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsStore: BrowserSettingsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storeFile = File(context.filesDir, "browser/downloads.json")
    private val serializer = ListSerializer(DownloadTask.serializer())
    private val mutex = Mutex()

    private val _tasks = MutableStateFlow(load())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val _speeds = MutableStateFlow<Map<String, Long>>(emptyMap())
    val speeds: StateFlow<Map<String, Long>> = _speeds.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val connections = ConcurrentHashMap<String, CopyOnWriteArraySet<Http.Conn>>()
    /** The probe's response, kept open so the first part starts streaming at once instead of reconnecting. */
    private val firstConns = ConcurrentHashMap<String, Http.Conn>()
    private val meters = ConcurrentHashMap<String, SpeedMeter>()
    @Volatile private var lastSave = 0L

    private val settings: BrowserSettings get() = settingsStore.settings.value

    private val device = DeviceMonitor(context) { schedule() }

    init {
        // Downloads that were running when the app was killed go back to the queue.
        _tasks.update { list -> list.map { if (it.status.isActive || it.status == DownloadStatus.Queued) it.copy(status = DownloadStatus.Queued) else it } }
        device.start()
        scope.launch { delay(1_500); schedule() }
        // Scheduled and waiting downloads are re-checked every half minute while there are any.
        scope.launch {
            while (true) {
                delay(30_000)
                if (_tasks.value.any { it.status == DownloadStatus.Waiting || it.status == DownloadStatus.Scheduled }) schedule()
            }
        }
    }

    /** Called by the alarm when a scheduled download is due (the app may have been closed). */
    fun wake() = schedule()

    // region Public API

    fun enqueue(request: NewDownload): String {
        val id = UUID.randomUUID().toString()
        val s = settings
        val stream = request.isStream || request.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
        val kind = if (stream) MediaKind.Video else request.kind
        val task = DownloadTask(
            id = id,
            url = request.url,
            fileName = MediaSniffer.sanitize(if (stream) request.fileName.substringBeforeLast('.') + ".ts" else request.fileName),
            kind = kind,
            folder = request.folder?.trim('/')?.takeIf { it.isNotBlank() } ?: folderFor(s, kind),
            mime = request.mime,
            totalBytes = request.sizeHint ?: -1,
            createdAt = System.currentTimeMillis(),
            referer = request.referer,
            userAgent = request.userAgent,
            cookies = request.cookies,
            maxParts = (request.maxParts ?: s.partsPerDownload).coerceIn(1, 32),
            stream = if (stream) StreamInfo(request.url) else null,
            pageUrl = request.pageUrl,
            scheduledAt = request.scheduledAt,
            wifiOnly = request.wifiOnly,
            expectedChecksum = request.expectedChecksum?.takeIf { it.isNotBlank() },
            status = when {
                request.startPaused -> DownloadStatus.Paused
                request.scheduledAt > System.currentTimeMillis() -> DownloadStatus.Scheduled
                else -> DownloadStatus.Queued
            },
        )
        _tasks.update { listOf(task) + it }
        save(force = true)
        schedule()
        return id
    }

    fun pause(id: String) {
        stop(id)
        update(id) { if (it.status == DownloadStatus.Completed) it else it.copy(status = DownloadStatus.Paused) }
        save(force = true)
        schedule()
    }

    fun resume(id: String) {
        update(id) { if (it.status == DownloadStatus.Completed) it else it.copy(status = DownloadStatus.Queued, error = null, retries = 0, autoRetry = false) }
        schedule()
    }

    /** Deletes the file of a download but keeps it in the list (before overwriting it with a new one). */
    fun deleteFileOnly(id: String) {
        stop(id)
        val t = _tasks.value.firstOrNull { it.id == id } ?: return
        DownloadOutput.delete(context, t.contentUri, t.filePath)
        _tasks.update { list -> list.filterNot { it.id == id } }
        save(force = true)
    }

    /** A fresh link for an existing download (links that expire): keeps what was downloaded and continues. */
    fun updateLink(id: String, url: String, cookies: String?, referer: String?, userAgent: String?) {
        stop(id)
        update(id) { it.copy(url = url, cookies = cookies ?: it.cookies, referer = referer ?: it.referer, userAgent = userAgent ?: it.userAgent, status = if (it.status == DownloadStatus.Completed) it.status else DownloadStatus.Queued, error = null, retries = 0) }
        save(force = true)
        schedule()
    }

    /** Starts now, ignoring a schedule. */
    fun startNow(id: String) {
        update(id) { if (it.status == DownloadStatus.Completed) it else it.copy(scheduledAt = 0, status = DownloadStatus.Queued, error = null) }
        save(force = true)
        schedule()
    }

    fun scheduleAt(id: String, at: Long) {
        stop(id)
        update(id) { if (it.status == DownloadStatus.Completed) it else it.copy(scheduledAt = at, status = DownloadStatus.Scheduled, error = null) }
        save(force = true)
        schedule()
    }

    fun setWifiOnly(id: String, on: Boolean) {
        update(id) { it.copy(wifiOnly = on) }
        save(force = true)
        schedule()
    }

    /** Renames a finished file. Returns the name it got (the system may add a number), or null on failure. */
    fun rename(id: String, newName: String): String? {
        val t = _tasks.value.firstOrNull { it.id == id } ?: return null
        val name = MediaSniffer.sanitize(newName).ifBlank { return null }
        val actual = DownloadFiles.rename(context, t.contentUri, t.filePath, name) ?: return null
        update(id) { it.copy(fileName = actual.first, filePath = actual.second ?: it.filePath) }
        save(force = true)
        return actual.first
    }

    /** Hashes the finished file and compares it with [expected]. Returns the result label. */
    suspend fun verify(id: String, expected: String): String {
        val t = _tasks.value.firstOrNull { it.id == id } ?: return "Not found"
        val algorithm = com.kaivoflow.core.browser.Checksums.algorithmFor(expected) ?: return "Not a known hash (MD5, SHA-1, SHA-256 or SHA-512)"
        val actual = kotlinx.coroutines.withContext(Dispatchers.IO) { DownloadFiles.hash(context, t.contentUri, t.filePath, algorithm) } ?: return "Couldn't read the file"
        val ok = com.kaivoflow.core.browser.Checksums.matches(expected, actual)
        val label = "$algorithm ${if (ok) "✓ matches" else "✗ does not match"}"
        update(id) { it.copy(expectedChecksum = expected, checksumResult = label) }
        save(force = true)
        return label
    }

    /** Hashes of a finished file, for copying. */
    suspend fun digest(id: String, algorithm: String): String? {
        val t = _tasks.value.firstOrNull { it.id == id } ?: return null
        return kotlinx.coroutines.withContext(Dispatchers.IO) { DownloadFiles.hash(context, t.contentUri, t.filePath, algorithm) }
    }

    /** Unpacks a finished ZIP into a folder next to it. Returns the folder and the number of files. */
    suspend fun extract(id: String): Result<Pair<String, Int>> {
        val t = _tasks.value.firstOrNull { it.id == id } ?: return Result.failure(IllegalStateException("Not found"))
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching { DownloadFiles.unzip(context, t.contentUri, t.filePath, t.folder + "/" + t.fileName.substringBeforeLast('.')) }
        }
    }

    fun retry(id: String) = resume(id)

    fun pauseAll() = _tasks.value.filter { it.status.isActive || it.status == DownloadStatus.Queued }.forEach { pause(it.id) }
    fun resumeAll() = _tasks.value.filter { it.status == DownloadStatus.Paused || it.status == DownloadStatus.Failed }.forEach { resume(it.id) }

    /** Removes from the list; with [deleteFile] the file goes too (always for unfinished downloads). */
    fun remove(id: String, deleteFile: Boolean) {
        stop(id)
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        if (deleteFile || task.status != DownloadStatus.Completed) DownloadOutput.delete(context, task.contentUri, task.filePath)
        File(context.cacheDir, "hls/$id").deleteRecursively()
        _tasks.update { list -> list.filterNot { it.id == id } }
        save(force = true)
        schedule()
    }

    fun clearFinished() {
        _tasks.update { list -> list.filterNot { it.status == DownloadStatus.Completed } }
        save(force = true)
    }

    /** Starts the same URL again as a new download. */
    fun redownload(id: String) {
        val t = _tasks.value.firstOrNull { it.id == id } ?: return
        enqueue(NewDownload(t.url, t.fileName, t.kind, t.mime, t.referer, t.userAgent, t.cookies, t.pageUrl, isStream = t.stream != null))
    }

    // endregion

    private fun folderFor(s: BrowserSettings, kind: MediaKind): String {
        val base = s.downloadFolder.trim().trim('/').ifBlank { BrowserSettings.DEFAULT_DOWNLOAD_FOLDER }
        return if (s.sortByType) "$base/${kind.folder}" else base
    }

    private fun schedule() {
        scope.launch {
            mutex.withLock {
                val s = settings
                val state = device.state()
                // Hold back what may not run now (schedule, network, Wi-Fi, battery) and release what may.
                _tasks.value.filter { it.status.isPending && !jobs.containsKey(it.id) }.forEach { t ->
                    val blocker = com.kaivoflow.core.browser.DownloadConditions.blocker(t, state, s.wifiOnlyDownloads, s.minBatteryPercent)
                    val status = when (blocker) { null -> DownloadStatus.Queued; is com.kaivoflow.core.browser.DownloadBlocker.Scheduled -> DownloadStatus.Scheduled; else -> DownloadStatus.Waiting }
                    val error = blocker?.label?.takeIf { blocker !is com.kaivoflow.core.browser.DownloadBlocker.Scheduled } ?: if (status == DownloadStatus.Queued) null else t.error
                    if (t.status != status || t.error != error) update(t.id) { it.copy(status = status, error = error) }
                }
                // Running downloads that lost their Wi-Fi or battery wait instead of eating mobile data.
                _tasks.value.filter { jobs.containsKey(it.id) && it.status.isActive }.forEach { t ->
                    val blocker = com.kaivoflow.core.browser.DownloadConditions.blocker(t.copy(scheduledAt = 0), state, s.wifiOnlyDownloads, s.minBatteryPercent)
                    if (blocker != null && blocker != com.kaivoflow.core.browser.DownloadBlocker.NoNetwork) {
                        stop(t.id)
                        update(t.id) { it.copy(status = DownloadStatus.Waiting, error = blocker.label) }
                    }
                }
                val running = jobs.keys.size
                val limit = s.maxConcurrentDownloads.coerceIn(1, 10)
                val queued = _tasks.value.filter { it.status == DownloadStatus.Queued && !jobs.containsKey(it.id) }.reversed()
                queued.take((limit - running).coerceAtLeast(0)).forEach { start(it.id) }
                ensureService()
                DownloadAlarm.set(context, _tasks.value.filter { it.status == DownloadStatus.Scheduled }.minOfOrNull { it.scheduledAt })
            }
        }
    }

    private fun start(id: String) {
        val job = scope.launch {
            try {
                update(id) { it.copy(status = DownloadStatus.Connecting, error = null) }
                val task = _tasks.value.first { it.id == id }
                if (task.stream != null) runStream(id) else runFile(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val message = e.message ?: e.javaClass.simpleName
                // Lost the connection: wait for it to come back instead of failing.
                val retryLater = settings.autoResumeOnNetwork && (!device.state().online || com.kaivoflow.core.browser.DownloadConditions.isNetworkError(message))
                update(id) {
                    if (retryLater) it.copy(status = DownloadStatus.Waiting, error = "Waiting for network", autoRetry = true, retries = 0)
                    else it.copy(status = DownloadStatus.Failed, error = message)
                }
                if (retryLater && device.state().online) scope.launch { delay(15_000); schedule() }
            } finally {
                jobs.remove(id)
                connections.remove(id)?.forEach { runCatching { it.disconnect() } }
                firstConns.remove(id)?.disconnect()
                meters.remove(id)
                _speeds.update { it - id }
                save(force = true)
                schedule()
            }
        }
        jobs[id] = job
    }

    private fun stop(id: String) {
        jobs.remove(id)?.cancel()
        connections.remove(id)?.forEach { runCatching { it.disconnect() } }
    }

    // region Plain files

    private suspend fun runFile(id: String) {
        var task = _tasks.value.first { it.id == id }
        // 1. Learn the size and whether ranges work (only on the first run).
        if (task.parts.isEmpty() || task.contentUri == null && task.filePath == null) {
            val probe = probe(task)
            // The name the person confirmed wins; the server's name is used only when ours says nothing (a hash or id).
            val serverName = probe.disposition?.let(MediaSniffer::parseContentDisposition)?.let(MediaSniffer::sanitize)
            val name = if (serverName != null && MediaSniffer.isMeaninglessName(task.fileName) && !MediaSniffer.isMeaninglessName(serverName)) serverName else task.fileName
            val total = probe.size ?: -1
            val parts = DownloadPlanner.initialParts(total, probe.resumable, task.maxParts)
            val (uri, path, actualName) = DownloadOutput.create(context, task.folder, name, probe.mime ?: task.mime)
            task = task.copy(totalBytes = total, resumable = probe.resumable, parts = parts, contentUri = uri, filePath = path, fileName = actualName, mime = probe.mime ?: task.mime)
            update(id) { task }
            save(force = true)
        } else if (!DownloadOutput.exists(context, task.contentUri, task.filePath)) {
            // The person deleted the half-finished file: start over.
            update(id) { it.copy(parts = emptyList(), contentUri = null, filePath = null) }
            return runFile(id)
        } else if (!task.resumable) {
            // Not resumable: the only way is from the start.
            task = task.copy(parts = DownloadPlanner.initialParts(task.totalBytes, false, 1))
            update(id) { task }
        }
        update(id) { it.copy(status = DownloadStatus.Downloading) }

        val output = DownloadOutput.open(context, task.contentUri, task.filePath)
        try {
            val parts = ConcurrentHashMap<Int, PartState>()
            task.parts.forEach { parts[it.index] = PartState(it) }
            val busy = ConcurrentHashMap.newKeySet<Int>()
            val partsLock = Any()
            val meter = SpeedMeter().also { meters[id] = it }
            val limiter = RateLimiter(settings.speedLimitKbps)
            val workers = if (task.resumable) task.maxParts.coerceIn(1, 32) else 1
            // Servers that limit connections answer 429/503; each such answer retires one connection.
            val allowed = java.util.concurrent.atomic.AtomicInteger(workers)

            fun snapshot(): List<DownloadPart> = parts.values.map { it.toPart() }.sortedBy { it.start }

            coroutineScope {
                // Progress reporter
                // Connections adapt like a download manager: a server that refuses one (429/503) gets fewer, and
                // after a calm stretch the engine tries one more again, up to the chosen number.
                val lastThrottle = AtomicLong(0)
                val reporter = launch {
                    val speed = Ema()
                    while (isActive) {
                        delay(500)
                        val now = System.currentTimeMillis()
                        if (allowed.get() < workers && now - lastThrottle.get() > 6_000) { allowed.incrementAndGet(); lastThrottle.set(now - 3_000) }
                        val done = parts.values.sumOf { it.downloaded.get() }
                        meter.add(System.currentTimeMillis(), done)
                        _speeds.update { it + (id to speed.sample(done)) }
                        update(id) { it.copy(parts = snapshot(), maxParts = allowed.get()) }
                        save()
                    }
                }
                val workerJobs = (0 until workers).map { worker ->
                    launch {
                        while (isActive) {
                            if (worker >= allowed.get()) {
                                // Parked until the server accepts more connections, or the file is done.
                                if (parts.values.all { it.isDone() }) break
                                delay(1_000); continue
                            }
                            val part: PartState = synchronized(partsLock) {
                                parts.values.filter { !it.isDone() && it.index !in busy }.minByOrNull { it.start }?.also { busy += it.index }
                                    ?: if (task.resumable && settings.smartSplit && busy.size < allowed.get()) {
                                        DownloadPlanner.split(snapshot())?.let { (updated, newPart) ->
                                            updated.forEach { p -> parts[p.index]?.end?.set(p.end) }
                                            PartState(newPart).also { ps -> parts[ps.index] = ps; busy += ps.index }
                                        }
                                    } else null
                            } ?: break
                            try {
                                fetchPart(id, task, part, output, limiter)
                            } catch (t: Throttled) {
                                // Give the part back for another connection and step down (to half at once on a burst).
                                val now = System.currentTimeMillis()
                                if (now - lastThrottle.get() > 1_000) allowed.updateAndGet { maxOf(1, it * 3 / 4) } else allowed.updateAndGet { maxOf(1, it - 1) }
                                lastThrottle.set(now)
                                delay(1_500)
                            } finally {
                                busy -= part.index
                            }
                        }
                    }
                }
                workerJobs.forEach { it.join() }
                reporter.cancel()
            }
            val finalParts = snapshot()
            update(id) { it.copy(parts = finalParts) }
            val finished = _tasks.value.first { it.id == id }
            val complete = finalParts.all { it.isDone } || (!finished.resumable && finished.totalBytes <= 0 && finalParts.single().downloaded > 0)
            if (!complete) error("Download stopped before the end")
            if (finished.totalBytes <= 0) output.truncate(finalParts.sumOf { it.downloaded })
        } finally {
            output.close()
        }
        val done = _tasks.value.first { it.id == id }
        DownloadOutput.publish(context, done.contentUri)
        update(id) {
            it.copy(status = DownloadStatus.Completed, finishedAt = System.currentTimeMillis(), totalBytes = if (it.totalBytes > 0) it.totalBytes else it.downloadedBytes, error = null)
        }
        DownloadNotifications.completed(context, _tasks.value.first { it.id == id })
        autoVerify(id)
    }

    private suspend fun autoVerify(id: String) {
        val expected = _tasks.value.firstOrNull { it.id == id }?.expectedChecksum ?: return
        runCatching { verify(id, expected) }
    }

    private class PartState(p: DownloadPart) {
        val index = p.index
        val start = p.start
        val end = AtomicLong(p.end)
        val downloaded = AtomicLong(p.downloaded)
        fun position() = start + downloaded.get()
        fun isDone() = end.get() >= 0 && position() > end.get()
        fun toPart() = DownloadPart(index, start, end.get(), downloaded.get())
    }

    private suspend fun fetchPart(id: String, task: DownloadTask, part: PartState, output: DownloadOutput, limiter: RateLimiter) {
        var attempt = 0
        while (true) {
            coroutineContext.ensureActive()
            if (part.isDone()) return
            try {
                val from = part.position()
                val to = part.end.get()
                // Part 0 continues on the probe's open response (no second handshake); others open their own range.
                val reused = if (part.index == 0 && from == 0L) firstConns.remove(id) else null
                val conn = reused ?: open(id, task.url, task, if (task.resumable) "bytes=$from-${if (to >= 0) to else ""}" else null)
                try {
                    val code = conn.responseCode
                    if (code == 429 || code == 503) throw Throttled(code)
                    if (task.resumable && code == 200 && from > 0) error("The server stopped supporting resume")
                    if (code !in 200..299) throw IOException("HTTP $code")
                    if (!task.resumable && from > 0) part.downloaded.set(0)
                    conn.inputStream.use { input -> copyRange(input, part, output, limiter) }
                } finally {
                    conn.disconnect()
                    connections[id]?.remove(conn)
                }
                if (part.end.get() < 0 || part.isDone()) return
                throw IOException("Connection closed early")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throttled) {
                throw e
            } catch (e: Throwable) {
                if (++attempt > settings.retryLimit) throw e
                update(id) { it.copy(retries = it.retries + 1, error = e.message) }
                delay(DownloadPlanner.backoffMs(attempt - 1))
            }
        }
    }

    /** The server refused another connection (429/503). Not an error: the engine uses fewer connections. */
    private class Throttled(code: Int) : IOException("Server limited connections (HTTP $code)")

    /** Smoothed bytes per second from successive progress totals. */
    private class Ema {
        private var lastBytes = -1L
        private var lastTime = 0L
        private var value = 0.0
        fun sample(bytes: Long): Long {
            val now = System.currentTimeMillis()
            if (lastBytes >= 0 && now > lastTime) {
                val inst = (bytes - lastBytes).coerceAtLeast(0) * 1000.0 / (now - lastTime)
                value = if (value == 0.0) inst else value * 0.65 + inst * 0.35
            }
            lastBytes = bytes; lastTime = now
            return value.toLong()
        }
    }

    private suspend fun copyRange(input: InputStream, part: PartState, output: DownloadOutput, limiter: RateLimiter) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            coroutineContext.ensureActive()
            val end = part.end.get()
            if (end >= 0 && part.position() > end) return
            val read = input.read(buffer)
            if (read < 0) return
            val allowed = if (end >= 0) minOf(read.toLong(), end - part.position() + 1).toInt() else read
            if (allowed <= 0) return
            output.write(part.position(), buffer, allowed)
            part.downloaded.addAndGet(allowed.toLong())
            limiter.consume(allowed)
        }
    }

    private data class Probe(val size: Long?, val resumable: Boolean, val mime: String?, val disposition: String?)

    private fun probe(task: DownloadTask): Probe {
        val conn = open(task.id, task.url, task, "bytes=0-")
        val code = conn.responseCode
        if (code !in 200..299) { conn.disconnect(); connections[task.id]?.remove(conn); throw IOException("HTTP $code") }
        val range = conn.getHeaderField("Content-Range")
        val resumable = code == 206 || conn.getHeaderField("Accept-Ranges")?.contains("bytes", true) == true
        val size = range?.substringAfterLast('/')?.toLongOrNull() ?: conn.contentLengthLong.takeIf { it > 0 }
        // Keep the body open: the first part reads from it straight away.
        firstConns.put(task.id, conn)?.disconnect()
        return Probe(size, resumable && size != null, conn.contentType?.substringBefore(';'), conn.getHeaderField("Content-Disposition"))
    }

    private fun open(id: String, url: String, task: DownloadTask, range: String?): Http.Conn {
        val conn = Http.get(url, task.userAgent, task.referer, task.cookies, range)
        connections.getOrPut(id) { CopyOnWriteArraySet() } += conn
        return conn
    }

    // endregion

    // region HLS streams

    private suspend fun runStream(id: String) {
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

    private fun countDone(dir: File, total: Int): Int = (0 until total).count { File(dir, "%06d.seg".format(it)).let { f -> f.exists() && f.length() > 0 } }

    private fun fetchText(id: String, url: String, task: DownloadTask): String = String(fetchBytes(id, url, task, null))

    private fun fetchBytes(id: String, url: String, task: DownloadTask, range: LongRange?): ByteArray {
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

    private fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    // endregion

    private fun update(id: String, change: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) change(it) else it } }
    }

    private fun ensureService() {
        val active = _tasks.value.any { it.status.isActive || it.status == DownloadStatus.Queued } || jobs.isNotEmpty()
        if (active && !DownloadService.running) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
        }
    }

    private fun save(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 1_500) return
        lastSave = now
        runCatching {
            storeFile.parentFile?.mkdirs()
            val tmp = File(storeFile.parentFile, storeFile.name + ".tmp")
            tmp.writeText(BrowserJson.encodeToString(serializer, _tasks.value))
            if (!tmp.renameTo(storeFile)) { storeFile.delete(); tmp.renameTo(storeFile) }
        }
    }

    private fun load(): List<DownloadTask> = runCatching {
        if (storeFile.exists()) BrowserJson.decodeFromString(serializer, storeFile.readText()) else emptyList()
    }.getOrDefault(emptyList())

    /** Keeps one download under a bytes-per-second ceiling. 0 = unlimited. */
    private class RateLimiter(kbps: Int) {
        private val limit = kbps.toLong() * 1024
        private var windowStart = System.currentTimeMillis()
        private var windowBytes = 0L

        suspend fun consume(bytes: Int) {
            if (limit <= 0) return
            val wait: Long
            synchronized(this) {
                windowBytes += bytes
                val elapsed = System.currentTimeMillis() - windowStart
                val expected = windowBytes * 1000 / limit
                wait = expected - elapsed
                if (elapsed > 2_000) { windowStart = System.currentTimeMillis(); windowBytes = 0 }
            }
            if (wait > 0) delay(wait.coerceAtMost(2_000))
        }
    }
}
