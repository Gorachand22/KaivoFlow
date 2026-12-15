package com.kaivoflow.feature.browser.plugins

import android.content.Context
import android.os.Build
import com.kaivoflow.core.browser.PluginId
import com.kaivoflow.core.browser.PluginPart
import com.kaivoflow.feature.browser.download.Http
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** What the Plugins page shows for one plugin. */
data class PluginState(
    val installed: Boolean = false,
    /** Versions of the installed parts, e.g. "yt-dlp 2026.12.06". */
    val versions: Map<PluginPart, String> = emptyMap(),
    /** 0..1 while installing or updating, else null. */
    val progress: Float? = null,
    val step: String? = null,
    val error: String? = null,
    /** A newer yt-dlp (or runtime) is out. */
    val updateAvailable: Boolean = false,
    val sizeBytes: Long = 0,
)

/**
 * Installs, updates and removes plugins. Everything comes from the projects' own official releases:
 * yt-dlp from github.com/yt-dlp, the Android Python and FFmpeg builds from Maven Central (the youtubedl-android
 * project, the same builds Seal uses). Nothing runs until the person installs it.
 */
@Singleton
class PluginManager @Inject constructor(@ApplicationContext private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    val root: File = File(context.filesDir, "plugins").apply { mkdirs() }
    private val stateFile = File(root, "installed.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Serializable
    private data class Saved(val versions: Map<String, String> = emptyMap(), val checkedAt: Long = 0, val latest: Map<String, String> = emptyMap())

    private var saved: Saved = runCatching { json.decodeFromString<Saved>(stateFile.readText()) }.getOrDefault(Saved())
    private val _states = MutableStateFlow(PluginId.entries.associateWith { stateOf(it) })
    val states: StateFlow<Map<PluginId, PluginState>> = _states.asStateFlow()
    private val jobs = HashMap<PluginId, Job>()

    // Folders of each part.
    val pythonDir get() = File(root, "python")
    val ytDlpFile get() = File(root, "yt-dlp/yt-dlp")
    val ffmpegDir get() = File(root, "ffmpeg")
    val homeDir get() = File(root, "home").apply { mkdirs() }
    val torrentDir get() = File(root, "torrent")
    /** The libtorrent engine for this phone, loaded straight into the app (no separate program). */
    val torrentLibrary get() = File(torrentDir, "libtorrent4j.so")

    private val abi: String = Build.SUPPORTED_ABIS.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") } ?: "arm64-v8a"
    /** Android only lets apps run their own downloaded programs through the system loader (Android 10+ rule). */
    val linker: String = if (abi.contains("64")) "/system/bin/linker64" else "/system/bin/linker"

    fun isInstalled(id: PluginId) = id.needs.all { partReady(it) }

    private fun partReady(part: PluginPart) = when (part) {
        PluginPart.Python -> File(pythonDir, "libpython.so").exists() && File(pythonDir, "usr/lib/libpython3.so").exists()
        PluginPart.YtDlp -> ytDlpFile.length() > 100_000
        PluginPart.FFmpeg -> File(ffmpegDir, "libffmpeg.so").exists()
        PluginPart.Torrent -> torrentLibrary.length() > 1_000_000
    }

    private fun stateOf(id: PluginId, base: PluginState = PluginState()): PluginState = base.copy(
        installed = isInstalled(id),
        versions = id.needs.mapNotNull { p -> saved.versions[p.name]?.let { p to it } }.toMap(),
        updateAvailable = isInstalled(id) && id.needs.any { p -> saved.latest[p.name]?.let { it != saved.versions[p.name] } == true },
        sizeBytes = id.needs.sumOf { dirOf(it).walkBottomUp().filter { f -> f.isFile }.sumOf { f -> f.length() } },
    )

    private fun dirOf(part: PluginPart) = when (part) { PluginPart.Python -> pythonDir; PluginPart.YtDlp -> ytDlpFile.parentFile!!; PluginPart.FFmpeg -> ffmpegDir; PluginPart.Torrent -> torrentDir }

    private fun publish(id: PluginId, change: (PluginState) -> PluginState) = _states.update { it + (id to change(it[id] ?: PluginState())) }
    private fun refresh() = _states.update { m -> PluginId.entries.associateWith { stateOf(it, m[it] ?: PluginState()).copy(progress = m[it]?.progress, step = m[it]?.step, error = m[it]?.error) } }

    private fun persist() {
        stateFile.writeText(json.encodeToString(Saved.serializer(), saved))
    }

    /** Installs or updates every part of [id] (parts already current are skipped unless [force]). */
    fun install(id: PluginId, force: Boolean = false) {
        if (jobs[id]?.isActive == true) return
        jobs[id] = scope.launch {
            lock.withLock {
                publish(id) { it.copy(progress = 0f, error = null, step = "Checking versions…") }
                try {
                    val latest = latestVersions(id.needs)
                    val todo = id.needs.filter { force || !partReady(it) || latest[it] != null && latest[it] != saved.versions[it.name] }
                    val weights = todo.associateWith { it.approxMb.toFloat() }
                    var doneWeight = 0f
                    val total = weights.values.sum().coerceAtLeast(1f)
                    for (part in todo) {
                        val version = latest[part] ?: "latest"
                        installPart(part, version) { f, step -> publish(id) { it.copy(progress = (doneWeight + f * weights[part]!!) / total, step = step) } }
                        doneWeight += weights[part]!!
                        saved = saved.copy(versions = saved.versions + (part.name to version))
                        persist()
                    }
                    saved = saved.copy(latest = saved.latest + latest.mapKeys { it.key.name }, checkedAt = System.currentTimeMillis())
                    persist()
                    publish(id) { it.copy(progress = null, step = null) }
                } catch (e: Throwable) {
                    publish(id) { it.copy(progress = null, step = null, error = e.message ?: e.javaClass.simpleName) }
                }
                refresh()
            }
        }
    }

    fun cancel(id: PluginId) { jobs.remove(id)?.cancel(); publish(id) { it.copy(progress = null, step = null) } }

    /** Deletes the parts only [id] uses (Python stays while another installed plugin needs it). */
    fun remove(id: PluginId) {
        scope.launch {
            lock.withLock {
                val shared = PluginId.entries.filter { it != id && isInstalled(it) }.flatMap { it.needs }.toSet()
                id.needs.filter { it !in shared }.forEach { part ->
                    dirOf(part).deleteRecursively()
                    saved = saved.copy(versions = saved.versions - part.name)
                }
                persist()
                refresh()
            }
        }
    }

    /**
     * Looks for newer releases at most once a day (or when [force]); with [autoUpdate] installs them right away.
     * yt-dlp changes every few days as sites change, so keeping it current is what keeps Bear working.
     */
    fun checkForUpdates(force: Boolean = false, autoUpdate: Boolean = true) {
        if (!force && System.currentTimeMillis() - saved.checkedAt < 24 * 3600_000L) return
        scope.launch {
            val installed = PluginId.entries.filter { isInstalled(it) }
            if (installed.isEmpty()) return@launch
            val latest = runCatching { latestVersions(installed.flatMap { it.needs }.distinct()) }.getOrNull() ?: return@launch
            saved = saved.copy(latest = saved.latest + latest.mapKeys { it.key.name }, checkedAt = System.currentTimeMillis())
            persist()
            refresh()
            if (autoUpdate) installed.filter { _states.value[it]?.updateAvailable == true }.forEach { install(it) }
        }
    }

    // region Sources

    private fun latestVersions(parts: List<PluginPart>): Map<PluginPart, String> = parts.associateWith { part ->
        when (part) {
            PluginPart.YtDlp -> text("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest").let { Regex("\"tag_name\"\\s*:\\s*\"([^\"]+)\"").find(it)?.groupValues?.get(1) } ?: "latest"
            PluginPart.Python, PluginPart.FFmpeg -> text("$MAVEN/library/maven-metadata.xml").let { Regex("<release>([^<]+)</release>").find(it)?.groupValues?.get(1) } ?: DEFAULT_RUNTIME
            // The engine must match the libtorrent4j classes built into the app, so it is pinned, never "latest".
            PluginPart.Torrent -> TORRENT_VERSION
        }
    }

    private fun text(url: String): String {
        val c = Http.get(url, "KaivoFlow", null, null, null)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode} from ${url.substringAfter("//").substringBefore('/')}")
            return c.inputStream.use { String(it.readBytes()) }
        } finally {
            c.disconnect()
        }
    }

    private fun installPart(part: PluginPart, version: String, progress: (Float, String) -> Unit) {
        when (part) {
            PluginPart.YtDlp -> {
                progress(0f, "Downloading yt-dlp $version…")
                val tmp = File(ytDlpFile.path + ".part").apply { parentFile?.mkdirs() }
                val c = Http.get("https://github.com/yt-dlp/yt-dlp/releases/download/$version/yt-dlp", "KaivoFlow", null, null, null)
                try {
                    if (c.responseCode !in 200..299) throw IOException("yt-dlp download: HTTP ${c.responseCode}")
                    val total = c.contentLengthLong
                    var got = 0L
                    c.inputStream.use { input -> tmp.outputStream().use { out ->
                        val buf = ByteArray(128 * 1024)
                        while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); got += n; if (total > 0) progress(got.toFloat() / total, "Downloading yt-dlp $version…") }
                    } }
                } finally { c.disconnect() }
                if (tmp.length() < 100_000) throw IOException("yt-dlp arrived incomplete")
                ytDlpFile.delete(); tmp.renameTo(ytDlpFile)
            }
            PluginPart.Python -> fromAar("library", version, pythonDir, listOf("libpython.so", "libpython.zip.so", "libqjs.so"), "Python", progress)
            PluginPart.FFmpeg -> fromAar("ffmpeg", version, ffmpegDir, listOf("libffmpeg.so", "libffmpeg.zip.so", "libffprobe.so"), "FFmpeg", progress)
            PluginPart.Torrent -> torrentEngine(progress)
        }
    }

    /** Takes this phone's files out of an official Android archive (range requests only) and unpacks the runtime. */
    private fun fromAar(artifact: String, version: String, dir: File, names: List<String>, label: String, progress: (Float, String) -> Unit) {
        val staging = File(dir.path + ".new").apply { deleteRecursively(); mkdirs() }
        val zip = RemoteZip("$MAVEN/$artifact/$version/$artifact-$version.aar")
        val entries = zip.entries().filter { e -> names.any { e.name == "jni/$abi/$it" } }
        if (entries.isEmpty()) throw IOException("$label has no build for this phone ($abi)")
        val total = entries.sumOf { it.compressed }.coerceAtLeast(1)
        var got = 0L
        entries.forEach { e ->
            zip.extract(e, File(staging, e.name.substringAfterLast('/'))) { n -> got += n; progress(got.toFloat() / total * 0.9f, "Downloading $label $version…") }
        }
        progress(0.92f, "Unpacking $label…")
        staging.listFiles()?.filter { it.name.endsWith(".zip.so") }?.forEach { RemoteZip.unpack(it, staging); it.delete() }
        staging.listFiles()?.filter { it.name.endsWith(".so") }?.forEach { it.setExecutable(true, true) }
        dir.deleteRecursively()
        if (!staging.renameTo(dir)) throw IOException("Could not install $label")
        progress(1f, "$label ready")
    }

    /** Takes only this phone's libtorrent engine out of the official libtorrent4j release on Maven Central. */
    private fun torrentEngine(progress: (Float, String) -> Unit) {
        val artifact = when (abi) {
            "arm64-v8a" -> "libtorrent4j-android-arm64"
            "armeabi-v7a" -> "libtorrent4j-android-arm"
            "x86_64" -> "libtorrent4j-android-x86_64"
            else -> "libtorrent4j-android-x86"
        }
        val staging = File(torrentDir.path + ".new").apply { deleteRecursively(); mkdirs() }
        val zip = RemoteZip("$TORRENT_MAVEN/$artifact/$TORRENT_VERSION/$artifact-$TORRENT_VERSION.jar")
        val entry = zip.entries().firstOrNull { it.name == "lib/$abi/libtorrent4j.so" } ?: throw IOException("Torrent has no build for this phone ($abi)")
        var got = 0L
        val total = entry.compressed.coerceAtLeast(1)
        zip.extract(entry, File(staging, "libtorrent4j.so")) { n -> got += n; progress(got.toFloat() / total * 0.95f, "Downloading Torrent engine…") }
        if (File(staging, "libtorrent4j.so").length() < 1_000_000) throw IOException("Torrent engine arrived incomplete")
        torrentDir.deleteRecursively()
        if (!staging.renameTo(torrentDir)) throw IOException("Could not install Torrent")
        progress(1f, "Torrent ready")
    }

    // endregion

    companion object {
        private const val TORRENT_MAVEN = "https://repo1.maven.org/maven2/org/libtorrent4j"
        /** Same as libtorrent4j in gradle/libs.versions.toml. */
        const val TORRENT_VERSION = "2.1.0-39"
        private const val MAVEN = "https://repo1.maven.org/maven2/io/github/junkfood02/youtubedl-android"
        private const val DEFAULT_RUNTIME = "0.18.1"
    }
}
