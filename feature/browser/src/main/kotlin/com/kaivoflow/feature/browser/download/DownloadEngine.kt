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
    /** Request headers the site needs (from Bear). */
    val headers: Map<String, String> = emptyMap(),
    /** A separate sound file to fetch and join into this one. */
    val audioUrl: String? = null,
    val audioHeaders: Map<String, String> = emptyMap(),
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
    @ApplicationContext internal val context: Context,
    private val settingsStore: BrowserSettingsStore,
    /** Made with the engine so the network-engine setting is in force before the first download. */
    internal val cronet: CronetSetup,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storeFile = File(context.filesDir, "browser/downloads.json")
    private val serializer = ListSerializer(DownloadTask.serializer())
    private val mutex = Mutex()

    internal val _tasks = MutableStateFlow(load())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    internal val _speeds = MutableStateFlow<Map<String, Long>>(emptyMap())
    val speeds: StateFlow<Map<String, Long>> = _speeds.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    internal val connections = ConcurrentHashMap<String, CopyOnWriteArraySet<Http.Conn>>()
    /** The probe's response, kept open so the first part starts streaming at once instead of reconnecting. */
    private val firstConns = ConcurrentHashMap<String, Http.Conn>()
    /** Where a download's link redirects to: parts go there straight, skipping a redirect per connection. */
    private val resolvedUrls = ConcurrentHashMap<String, String>()
    /** How many connections each server accepted at once, learned while downloading, so its next file starts there. */
    private val hostLimits = ConcurrentHashMap<String, Int>()
    internal val meters = ConcurrentHashMap<String, SpeedMeter>()
    @Volatile private var lastSave = 0L
    private val savePending = java.util.concurrent.atomic.AtomicBoolean(false)
    private val saveThread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "kaivo-downloads-save").apply { isDaemon = true } }

    internal val settings: BrowserSettings get() = settingsStore.settings.value

    private val device = DeviceMonitor(context) { schedule() }
    private val locks = DownloadLocks(context)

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
            fileName = MediaSniffer.sanitize(if (stream) streamStem(request.fileName) + ".ts" else request.fileName),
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
            headers = request.headers,
            audioUrl = request.audioUrl,
            audioHeaders = request.audioHeaders,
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
                locks.hold(jobs.isNotEmpty())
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
                coroutineScope {
                    // The sound file (when a site serves it apart) downloads at the same time as the picture.
                    val sound = task.audioUrl?.let { url -> async(Dispatchers.IO) { fetchToFile(id, url, task.audioHeaders, task, File(joinDir(), "$id.sound")) } }
                    if (task.stream != null) runStream(id) else try {
                        runFile(id, sound)
                    } catch (changed: FileChanged) {
                        // The server now has a different file under this link: what was saved would mix two files.
                        // Start once more from zero instead of finishing a broken file.
                        val t = _tasks.value.first { it.id == id }
                        DownloadOutput.delete(context, t.contentUri, t.filePath)
                        update(id) { it.copy(parts = emptyList(), contentUri = null, filePath = null, error = null) }
                        runFile(id, sound)
                    }
                }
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
                resolvedUrls.remove(id)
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

    private suspend fun runFile(id: String, sound: kotlinx.coroutines.Deferred<File>? = null) {
        var task = _tasks.value.first { it.id == id }
        var fresh = false
        // 1. Learn the size and whether ranges work (only on the first run).
        if (task.parts.isEmpty() || task.contentUri == null && task.filePath == null) {
            val probe = probe(task)
            // A file that cannot fit fails now, not after most of it has downloaded.
            probe.size?.let { size ->
                val free = DownloadOutput.freeBytes()
                if (size > free) {
                    firstConns.remove(id)?.disconnect()
                    error("Not enough storage: needs ${size / (1024 * 1024)} MB, ${free / (1024 * 1024)} MB free")
                }
            }
            fresh = true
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
            return runFile(id, sound)
        } else if (!task.resumable) {
            // Not resumable: the only way is from the start.
            task = task.copy(parts = DownloadPlanner.initialParts(task.totalBytes, false, 1))
            update(id) { task }
        }
        update(id) { it.copy(status = DownloadStatus.Downloading) }

        val output = DownloadOutput.open(context, task.contentUri, task.filePath)
        try {
            // A big new file is reserved on storage in one go before its parts start writing far apart.
            if (fresh && task.resumable && task.totalBytes >= PREALLOCATE_FROM_BYTES) output.preallocate(task.totalBytes)
            val parts = ConcurrentHashMap<Int, PartState>()
            task.parts.forEach { parts[it.index] = PartState(it) }
            val busy = ConcurrentHashMap.newKeySet<Int>()
            val partsLock = Any()
            val meter = SpeedMeter().also { meters[id] = it }
            val limiter = RateLimiter(settings.speedLimitKbps)
            val workers = if (task.resumable) task.maxParts.coerceIn(1, 32) else 1
            // Servers that limit connections answer 429/503; each such answer retires one connection.
            val host = runCatching { java.net.URI(task.url).host }.getOrNull().orEmpty()
            // A server that limited us before starts at what it accepted (plus one to check it still holds).
            val allowed = java.util.concurrent.atomic.AtomicInteger(hostLimits[host]?.let { minOf(workers, it + 1) } ?: workers)

            fun snapshot(): List<DownloadPart> = parts.values.map { it.toPart() }.sortedBy { it.start }
            val lastBytesAt = AtomicLong(System.currentTimeMillis())
            /** The most connections the server has served at the same time for this file. */
            val peakFlowing = java.util.concurrent.atomic.AtomicInteger(0)

            coroutineScope {
                // Progress reporter
                // Connections adapt like a download manager: a server that refuses one (429/503) gets fewer, and
                // after a calm stretch the engine tries one more again, up to the chosen number.
                val lastThrottle = AtomicLong(0)
                val reporter = launch {
                    val speed = Ema()
                    var lastDone = -1L
                    while (isActive) {
                        delay(500)
                        val now = System.currentTimeMillis()
                        if (allowed.get() < workers && now - lastThrottle.get() > 6_000) { allowed.incrementAndGet(); lastThrottle.set(now - 3_000) }
                        val done = parts.values.sumOf { it.downloaded.get() }
                        if (done != lastDone) { lastDone = done; lastBytesAt.set(now) }
                        val flowingNow = parts.values.count { it.flowing }
                        peakFlowing.updateAndGet { maxOf(it, flowingNow) }
                        if (task.resumable && peakFlowing.get() > 0) {
                            // The server has served this file, so a connection that waits long for its first byte was
                            // dropped by it: cut it, its whole part goes back to a connection that works.
                            parts.values.filter { !it.flowing && it.waitingSince > 0 && now - it.waitingSince > STUCK_FIRST_BYTE_MS }
                                .forEach { stuck -> stuck.waitingSince = 0; stuck.cancel?.let { c -> runCatching { c() } } }
                        }
                        // Every connection keeps failing and nothing arrives: the server is gone, stop instead of spinning.
                        if (now - lastBytesAt.get() > NO_BYTES_FAIL_MS) throw IOException(parts.values.firstNotNullOfOrNull { it.lastError }?.takeUnless { it.equals("Canceled", ignoreCase = true) } ?: "The server stopped answering")
                        meter.add(System.currentTimeMillis(), done)
                        _speeds.update { it + (id to speed.sample(done)) }
                        update(id) { it.copy(parts = snapshot(), maxParts = allowed.get()) }
                        save()
                    }
                }
                val workerJobs = (0 until workers).map {
                    launch {
                        while (isActive) {
                            // Any idle worker may take work while fewer connections are open than the server allows.
                            var parked = false
                            val part: PartState? = synchronized(partsLock) {
                                if (busy.size >= allowed.get()) { parked = true; return@synchronized null }
                                parts.values.filter { !it.isDone() && it.index !in busy }.minByOrNull { it.start }?.also { busy += it.index }
                                    ?: if (task.resumable && settings.smartSplit) {
                                        // Only a part that would still run long at its own speed is cut (an almost-done one is left alone).
                                        DownloadPlanner.split(snapshot()) { p -> parts[p.index]?.let { it.flowing && DownloadPlanner.shouldSplit(p.remaining, it.speed()) } ?: false }?.let { (updated, newPart) ->
                                            updated.forEach { p -> parts[p.index]?.end?.set(p.end) }
                                            PartState(newPart).also { ps -> parts[ps.index] = ps; busy += ps.index }
                                        }
                                    } else null
                            }
                            if (part == null) {
                                // Nothing to take right now (the rest is being fetched): stay ready instead of quitting,
                                // so a part another connection gives back, or a new cut, finds this one.
                                if (parts.values.all { it.isDone() }) break
                                delay(if (parked) 1_000 else 300); continue
                            }
                            try {
                                fetchPart(id, task, part, output, limiter) {
                                    // Hand a part back (instead of failing the file) once the server has served it: the
                                    // no-bytes limit above still stops a server that is gone.
                                    peakFlowing.get() > 0
                                }
                            } catch (t: Throttled) {
                                // Give the part back for another connection and step down (to half at once on a burst).
                                val now = System.currentTimeMillis()
                                if (t.code == 0) {
                                    // Refused or dropped: keep as many as are really flowing, plus one that keeps trying.
                                    // Never below what the server has already served at once.
                                    val flowing = parts.values.count { it.flowing }
                                    allowed.updateAndGet { maxOf(1, minOf(it, maxOf(flowing + 1, peakFlowing.get()))) }
                                } else {
                                    if (now - lastThrottle.get() > 1_000) allowed.updateAndGet { maxOf(1, it * 3 / 4) } else allowed.updateAndGet { maxOf(1, it - 1) }
                                    // The connections the server is serving right now are clearly allowed: never go below them.
                                    val flowing = parts.values.count { it.flowing }
                                    allowed.updateAndGet { maxOf(it, flowing) }
                                }
                                lastThrottle.set(now)
                                // Learn the limit only while the server keeps serving others (an outage is not a limit).
                                if (host.isNotEmpty() && parts.values.any { it.flowing }) hostLimits[host] = allowed.get()
                                delay(1_500)
                            } finally {
                                busy -= part.index
                            }
                        }
                    }
                }
                workerJobs.forEach { it.join() }
                reporter.cancel()
                // What this file showed about the server is what the next one starts with.
                if (host.isNotEmpty() && hostLimits.containsKey(host)) {
                    if (peakFlowing.get() >= workers) hostLimits.remove(host) else hostLimits[host] = maxOf(1, peakFlowing.get())
                }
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
        if (sound != null) joinSound(id, sound.await()) else ensureContainer(id)
        val done = _tasks.value.first { it.id == id }
        DownloadOutput.publish(context, done.contentUri)
        update(id) {
            it.copy(status = DownloadStatus.Completed, finishedAt = System.currentTimeMillis(), totalBytes = if (it.totalBytes > 0) it.totalBytes else it.downloadedBytes, error = null)
        }
        DownloadNotifications.completed(context, _tasks.value.first { it.id == id })
        autoVerify(id)
    }

    internal suspend fun autoVerify(id: String) {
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

        /** When the current connection of this part started, and how much it had then: its own speed. */
        @Volatile private var since = 0L
        @Volatile private var sinceBytes = 0L
        /** True while a connection is reading this part's bytes. */
        @Volatile var flowing = false
        /** The connection fetching this part, and since when it waits for its first byte (0 = not waiting). */
        @Volatile var cancel: (() -> Unit)? = null
        @Volatile var waitingSince = 0L
        /** Why this part's last connection failed, for the message when the whole file has to stop. */
        @Volatile var lastError: String? = null
        fun connected() { since = System.currentTimeMillis(); sinceBytes = downloaded.get(); flowing = true; waitingSince = 0 }
        fun speed(): Long {
            val elapsed = System.currentTimeMillis() - since
            return if (since == 0L || elapsed < 1_000) 0 else (downloaded.get() - sinceBytes) * 1000 / elapsed
        }
    }

    private suspend fun fetchPart(
        id: String,
        task: DownloadTask,
        part: PartState,
        output: DownloadOutput,
        limiter: RateLimiter,
        canHandBack: () -> Boolean = { false },
    ) {
        var attempt = 0
        while (true) {
            coroutineContext.ensureActive()
            if (part.isDone()) return
            val from = part.position()
            try {
                val to = part.end.get()
                // Part 0 continues on the probe's open response (no second handshake); others open their own range.
                val reused = if (part.index == 0 && from == 0L) firstConns.remove(id) else null
                part.waitingSince = System.currentTimeMillis()
                val target = resolvedUrls[id] ?: task.url
                val conn = reused ?: open(id, target, task, if (task.resumable) "bytes=$from-${if (to >= 0) to else ""}" else null, onCall = { part.cancel = it })
                try {
                    val code = conn.responseCode
                    if (code == 429 || code == 503) throw Throttled(code)
                    if (target != task.url && code in setOf(401, 403, 404, 410)) {
                        // The address the link redirected to has expired: go through the original link again.
                        resolvedUrls.remove(id, target)
                        throw RetryNow()
                    }
                    if (code == 206 && reused == null) checkRange(conn.getHeaderField("Content-Range"), from, task.totalBytes)
                    if (task.resumable && code == 200 && from > 0) error("The server stopped supporting resume")
                    if (code !in 200..299) throw IOException("HTTP $code")
                    if (!task.resumable && from > 0) part.downloaded.set(0)
                    part.connected()
                    conn.inputStream.use { input -> copyRange(input, part, output, limiter) }
                } finally {
                    part.flowing = false
                    part.cancel = null
                    part.waitingSince = 0
                    conn.disconnect()
                    connections[id]?.remove(conn)
                }
                if (part.end.get() < 0 || part.isDone()) return
                throw IOException("Connection closed early")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throttled) {
                throw e
            } catch (e: FileChanged) {
                throw e
            } catch (e: RetryNow) {
                continue
            } catch (e: Throwable) {
                // A full disk does not get better by trying again: stop the file with a clear reason.
                if (e.message?.contains("ENOSPC") == true || e.message?.contains("No space left", ignoreCase = true) == true) {
                    throw IOException("Storage is full: free some space and resume")
                }
                part.lastError = e.message
                // This connection got nothing (the server dropped or refused it) while others are flowing: the server
                // allows fewer connections than we opened. Give the part back to a working connection and use one less.
                if (part.position() == from && task.resumable && canHandBack()) throw Throttled(0)
                if (++attempt > settings.retryLimit) throw e
                update(id) { it.copy(retries = it.retries + 1, error = e.message) }
                delay(DownloadPlanner.backoffMs(attempt - 1))
            }
        }
    }

    /**
     * Checks that a ranged answer starts where this part asked and belongs to the same file. A proxy that sends
     * another range, or a file replaced on the server between sessions, would otherwise be written in silently.
     */
    private fun checkRange(contentRange: String?, from: Long, total: Long) {
        val m = contentRange?.let { Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)").find(it) } ?: return
        val start = m.groupValues[1].toLong()
        val size = m.groupValues[3].toLongOrNull()
        if (total > 0 && size != null && size != total) throw FileChanged()
        if (start != from) throw IOException("The server sent the wrong part of the file")
    }

    /** The file behind the link is not the one this download started with. */
    private class FileChanged : IOException("The file changed on the server")

    /** Try the part again at once (not a failure). */
    private class RetryNow : IOException("retry")

    /** "clip.m3u8", "clip.m3u8.ts" and "clip.mpd" all save as "clip": the playlist's extension is not the file's. */
    private fun streamStem(name: String): String {
        var stem = name
        while (stem.substringAfterLast('.', "").lowercase() in setOf("m3u8", "m3u", "mpd", "ts", "mp4")) stem = stem.substringBeforeLast('.')
        return stem.ifBlank { name.substringBeforeLast('.') }
    }

    private fun joinDir() = File(context.cacheDir, "join").apply { mkdirs() }

    /**
     * Downloads [url] into [file] with several connections when the server allows ranges (the sound track of a
     * video, usually a few MB). Any earlier partial copy is thrown away: sound files are small.
     */
    private suspend fun fetchToFile(id: String, url: String, headers: Map<String, String>, task: DownloadTask, file: File): File = coroutineScope {
        file.delete()
        val first = open(id, url, task, "bytes=0-", headers = headers)
        val code = first.responseCode
        if (code !in 200..299) { first.disconnect(); throw IOException("Sound track: HTTP $code") }
        val total = first.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: first.contentLengthLong
        java.io.RandomAccessFile(file, "rw").use { raf ->
            if (code != 206 || total < 4L * 1024 * 1024) {
                first.inputStream.use { input -> java.io.FileOutputStream(raf.fd).let { out -> input.copyTo(out, 256 * 1024) } }
                first.disconnect()
                return@use
            }
            raf.setLength(total)
            val pieces = 8
            val step = (total + pieces - 1) / pieces
            val lock = Any()
            suspend fun piece(n: Int, conn: Http.Conn?) {
                val from = n * step
                val to = minOf(total, from + step) - 1
                var pos = from
                var attempt = 0
                while (pos <= to) {
                    val c = if (pos == from && conn != null) conn else open(id, url, task, "bytes=$pos-$to", headers = headers)
                    try {
                        if (c !== conn && c.responseCode != 206) throw IOException("Sound track: HTTP ${c.responseCode}")
                        val buf = ByteArray(64 * 1024)
                        c.inputStream.use { input ->
                            while (pos <= to) {
                                val want = minOf(buf.size.toLong(), to - pos + 1).toInt()
                                val n2 = input.read(buf, 0, want)
                                if (n2 < 0) break
                                synchronized(lock) { raf.seek(pos); raf.write(buf, 0, n2) }
                                pos += n2
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (++attempt > settings.retryLimit) throw e
                        delay(DownloadPlanner.backoffMs(attempt - 1))
                    } finally {
                        c.disconnect()
                    }
                }
            }
            (0 until pieces).map { n -> async(Dispatchers.IO) { piece(n, if (n == 0) first else null) } }.forEach { it.await() }
        }
        file
    }

    /** Joins the downloaded picture with its sound file into the same download, then removes the sound file. */
    private suspend fun joinSound(id: String, sound: File) {
        update(id) { it.copy(status = DownloadStatus.Merging, note = "Joining video and sound…") }
        val t = _tasks.value.first { it.id == id }
        val out = File(joinDir(), "$id.joined")
        val picture = com.kaivoflow.feature.browser.media.MediaMux.Source(path = t.filePath, uri = t.contentUri?.let(android.net.Uri::parse))
        try {
            val result = com.kaivoflow.feature.browser.media.MediaJoin.join(
                context, picture, com.kaivoflow.feature.browser.media.MediaMux.Source(sound.path), out,
                mp4Only = t.fileName.endsWith(".mp4", ignoreCase = true),
            )
            replaceWith(id, out, result.ext, "Video + sound joined" + if (result.way == com.kaivoflow.feature.browser.media.MediaJoin.Way.Converted) " (converted to H.264)" else "")
        } finally {
            out.delete(); sound.delete()
        }
    }

    /** Puts [out] in place of the download's bytes, fixing the name's extension to [ext]. */
    private suspend fun replaceWith(id: String, out: File, ext: String, note: String) {
        val t = _tasks.value.first { it.id == id }
        kotlinx.coroutines.withContext(Dispatchers.IO) { com.kaivoflow.feature.browser.media.MediaMux.copyOver(context, out, t.contentUri, t.filePath) }
        val size = out.length()
        update(id) { it.copy(totalBytes = size, parts = listOf(DownloadPart(0, 0, size - 1, size)), note = note, mime = mimeFor(ext) ?: it.mime) }
        if (!t.fileName.endsWith(".$ext", ignoreCase = true)) {
            val renamed = t.fileName.substringBeforeLast('.') + ".$ext"
            DownloadFiles.rename(context, t.contentUri, t.filePath, renamed)?.let { (name, path) -> update(id) { it.copy(fileName = name, filePath = path ?: it.filePath) } }
        }
    }

    private fun mimeFor(ext: String) = when (ext.lowercase()) {
        "mp4", "m4v" -> "video/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; "m4a" -> "audio/mp4"; else -> null
    }

    /**
     * A name ending in .mp4 must hold an MP4. When the server sent something else (MKV, WebM, TS, FLV, AVI) and
     * the person asked for MP4, the file is really converted: tracks copied when they fit, re-encoded when not.
     * Other wishes (.mkv from an MP4) need FFmpeg; without it the name is put back to what the file is.
     */
    private suspend fun ensureContainer(id: String) {
        val t = _tasks.value.first { it.id == id }
        if (t.kind != MediaKind.Video && t.kind != MediaKind.Audio) return
        val wanted = t.fileName.substringAfterLast('.', "").lowercase()
        val source = com.kaivoflow.feature.browser.media.MediaMux.Source(path = t.filePath, uri = t.contentUri?.let(android.net.Uri::parse))
        val real = kotlinx.coroutines.withContext(Dispatchers.IO) { com.kaivoflow.feature.browser.media.MediaJoin.sniff(context, source) } ?: return
        val same = real == wanted || (real == "mp4" && wanted in setOf("m4v", "mov", "m4a", "3gp")) || (real == "mkv" && wanted == "mka") || (real == "webm" && wanted in setOf("weba", "mkv"))
        if (same || wanted.isEmpty()) return
        val out = File(joinDir(), "$id.container")
        try {
            when {
                wanted in setOf("mp4", "m4v") -> {
                    update(id) { it.copy(status = DownloadStatus.Merging, note = "${real.uppercase()} → MP4…") }
                    val r = com.kaivoflow.feature.browser.media.MediaJoin.join(context, source, null, out, mp4Only = true)
                    replaceWith(id, out, wanted, "${real.uppercase()} → MP4 " + r.way.label)
                }
                wanted in setOf("mkv", "webm") && com.kaivoflow.feature.browser.media.Ffmpeg.available(context) -> {
                    update(id) { it.copy(status = DownloadStatus.Merging, note = "${real.uppercase()} → ${wanted.uppercase()}…") }
                    val input = t.filePath?.takeIf { File(it).canRead() } ?: run {
                        val f = File(joinDir(), "$id.in"); context.contentResolver.openInputStream(android.net.Uri.parse(t.contentUri))!!.use { i -> f.outputStream().use { i.copyTo(it, 1 shl 20) } }; f.path
                    }
                    val target = File(joinDir(), "$id.out.$wanted")
                    try { com.kaivoflow.feature.browser.media.Ffmpeg.join(context, input, null, target); replaceWith(id, target, wanted, "${real.uppercase()} → ${wanted.uppercase()} copied with FFmpeg") }
                    finally { target.delete(); File(joinDir(), "$id.in").delete() }
                }
                else -> keepReal(id, real, wanted)
            }
        } catch (e: Exception) {
            // Never lose the download: keep it as it came, under its true extension.
            keepReal(id, real, wanted, "Could not convert to ${wanted.uppercase()}: ${e.message}")
        } finally {
            out.delete()
        }
    }

    private fun keepReal(id: String, real: String, wanted: String, why: String? = null) {
        val t = _tasks.value.first { it.id == id }
        // "x.mp4.mkv" (a name an older build left) becomes "x.mp4", never "x.mp4.mp4".
        val renamed = t.fileName.substringBeforeLast('.').let { if (it.endsWith(".$real", true)) it.dropLast(real.length + 1) else it } + ".$real"
        DownloadFiles.rename(context, t.contentUri, t.filePath, renamed)?.let { (name, path) -> update(id) { it.copy(fileName = name, filePath = path ?: it.filePath) } }
        update(id) {
            it.copy(
                mime = mimeFor(real) ?: it.mime,
                note = why ?: ("The file is really ${real.uppercase()} inside, so it is named .$real" +
                    if (wanted in setOf("mkv", "webm")) " (the FFmpeg plugin can make a real ${wanted.uppercase()})" else ""),
            )
        }
    }

    /**
     * Adds a file made on the phone (a Hawk recording or a conversion) to the downloads list as finished, so it
     * shows, opens and shares like any download. The file is copied into Download/<folder>.
     */
    suspend fun addFinished(file: File, fileName: String, kind: MediaKind, mime: String, pageUrl: String?, sourceUrl: String): String = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val s = settings
        val folder = folderFor(s, kind)
        val (uri, path, actualName) = DownloadOutput.create(context, folder, MediaSniffer.sanitize(fileName), mime)
        com.kaivoflow.feature.browser.media.MediaMux.copyOver(context, file, uri, path)
        DownloadOutput.publish(context, uri)
        val size = file.length()
        val now = System.currentTimeMillis()
        val task = DownloadTask(
            id = UUID.randomUUID().toString(), url = sourceUrl, fileName = actualName, kind = kind, folder = folder, mime = mime,
            totalBytes = size, parts = listOf(DownloadPart(0, 0, size - 1, size)), status = DownloadStatus.Completed,
            createdAt = now, finishedAt = now, contentUri = uri, filePath = path, pageUrl = pageUrl,
        )
        _tasks.update { listOf(task) + it }
        save(force = true)
        DownloadNotifications.completed(context, task)
        task.id
    }

    /** Re-encodes a finished download with Media3 (codec, size or sound only) into a new download. */
    suspend fun convert(id: String, preset: com.kaivoflow.feature.browser.media.ConvertPreset, onProgress: (Int) -> Unit): String {
        val t = _tasks.value.first { it.id == id }
        val input = t.contentUri?.let(android.net.Uri::parse) ?: android.net.Uri.fromFile(File(t.filePath ?: error("The file is gone")))
        val out = File(joinDir(), "convert-$id.${preset.ext}")
        try {
            com.kaivoflow.feature.browser.media.MediaConvert.convert(context, input, preset, out, onProgress)
            val stem = t.fileName.substringBeforeLast('.')
            val suffix = when (preset) { com.kaivoflow.feature.browser.media.ConvertPreset.Smaller720 -> " (720p)"; com.kaivoflow.feature.browser.media.ConvertPreset.Smaller480 -> " (480p)"; else -> "" }
            val audio = preset == com.kaivoflow.feature.browser.media.ConvertPreset.AudioOnly
            return addFinished(out, "$stem$suffix.${preset.ext}", if (audio) MediaKind.Audio else MediaKind.Video, if (audio) "audio/mp4" else "video/mp4", t.pageUrl, t.url)
        } finally {
            out.delete()
        }
    }

    /** The server refused another connection (429/503). Not an error: the engine uses fewer connections. */
    private class Throttled(val code: Int) : IOException(if (code > 0) "Server limited connections (HTTP $code)" else "Server refused another connection")

    /** Smoothed bytes per second from successive progress totals. */
    internal class Ema {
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
        conn.finalUrl.takeIf { it != task.url && it.startsWith("http") }?.let { resolvedUrls[task.id] = it }
        return Probe(size, resumable && size != null, conn.contentType?.substringBefore(';'), conn.getHeaderField("Content-Disposition"))
    }

    internal fun open(id: String, url: String, task: DownloadTask, range: String?, onCall: ((() -> Unit) -> Unit)? = null, headers: Map<String, String> = task.headers): Http.Conn {
        val conn = Http.get(url, task.userAgent, task.referer, task.cookies, range, onCall = onCall, headers = headers)
        connections.getOrPut(id) { CopyOnWriteArraySet() } += conn
        return conn
    }

    // endregion

    // region HLS streams
    // endregion

    internal fun update(id: String, change: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) change(it) else it } }
    }

    private fun ensureService() {
        val active = _tasks.value.any { it.status.isActive || it.status == DownloadStatus.Queued } || jobs.isNotEmpty()
        if (active && !DownloadService.running) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
        }
    }

    /**
     * Writes the list on its own thread: with a long history the file is megabytes, and encoding it on the caller
     * (the screen, or a running download) cost a visible pause each time. Saves that pile up while one is being
     * written become one write of the latest list.
     */
    internal fun save(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 1_500) return
        lastSave = now
        if (savePending.getAndSet(true)) return
        saveThread.execute {
            savePending.set(false)
            runCatching {
                storeFile.parentFile?.mkdirs()
                val tmp = File(storeFile.parentFile, storeFile.name + ".tmp")
                tmp.writeText(BrowserJson.encodeToString(serializer, _tasks.value.map(::slim)))
                if (!tmp.renameTo(storeFile)) { storeFile.delete(); tmp.renameTo(storeFile) }
            }
        }
    }


    private fun load(): List<DownloadTask> = runCatching {
        if (storeFile.exists()) BrowserJson.decodeFromString(serializer, storeFile.readText()).map(::slim) else emptyList()
    }.getOrDefault(emptyList())

    /**
     * A finished download no longer needs its connection map (only a running one resumes from it). With a long
     * list it was most of the file, rewritten every second and a half while anything downloads.
     */
    private fun slim(t: DownloadTask): DownloadTask = if (t.status == DownloadStatus.Completed && t.parts.isNotEmpty()) t.copy(parts = emptyList()) else t

    /** Keeps one download under a bytes-per-second ceiling. 0 = unlimited. */
    internal class RateLimiter(kbps: Int) {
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

/** New files at least this big are reserved on storage in one call before downloading. */
private const val PREALLOCATE_FROM_BYTES = 10L * 1024 * 1024

/** A file that receives no byte from any connection for this long has lost its server. */
private const val NO_BYTES_FAIL_MS = 45_000L

/** A part connection that brings no byte for this long while other connections of the file flow is cut. */
private const val STUCK_FIRST_BYTE_MS = 6_000L
