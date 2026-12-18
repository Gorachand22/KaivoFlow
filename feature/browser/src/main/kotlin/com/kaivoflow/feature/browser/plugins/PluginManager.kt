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
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.BufferedInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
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
class PluginManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val frpRuntime: FrpRuntimeStore,
) {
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
    val frpDir get() = File(root, "frp")
    val frpcFile get() = File(frpDir, "frpc")

    private val abi: String = Build.SUPPORTED_ABIS.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") } ?: "arm64-v8a"
    /** Android only lets apps run their own downloaded programs through the system loader (Android 10+ rule). */
    val linker: String = if (abi.contains("64")) "/system/bin/linker64" else "/system/bin/linker"

    fun isInstalled(id: PluginId) = id.needs.all { partReady(it) }

    private fun partReady(part: PluginPart) = when (part) {
        PluginPart.Python -> File(pythonDir, "libpython.so").exists() && File(pythonDir, "usr/lib/libpython3.so").exists()
        PluginPart.YtDlp -> ytDlpFile.length() > 100_000
        PluginPart.FFmpeg -> File(ffmpegDir, "libffmpeg.so").exists()
        PluginPart.Torrent -> torrentLibrary.length() > 1_000_000
        PluginPart.Frpc -> validFrpcBinary(frpcFile)
    }

    private fun stateOf(id: PluginId, base: PluginState = PluginState()): PluginState = base.copy(
        installed = isInstalled(id),
        versions = id.needs.mapNotNull { p -> saved.versions[p.name]?.let { p to it } }.toMap(),
        updateAvailable = isInstalled(id) && id.needs.any { p -> saved.latest[p.name]?.let { it != saved.versions[p.name] } == true },
        sizeBytes = id.needs.sumOf { dirOf(it).walkBottomUp().filter { f -> f.isFile }.sumOf { f -> f.length() } },
    )

    private fun dirOf(part: PluginPart) = when (part) { PluginPart.Python -> pythonDir; PluginPart.YtDlp -> ytDlpFile.parentFile!!; PluginPart.FFmpeg -> ffmpegDir; PluginPart.Torrent -> torrentDir; PluginPart.Frpc -> frpDir }

    private fun publish(id: PluginId, change: (PluginState) -> PluginState) = _states.update { it + (id to change(it[id] ?: PluginState())) }
    private fun refresh() = _states.update { m -> PluginId.entries.associateWith { stateOf(it, m[it] ?: PluginState()).copy(progress = m[it]?.progress, step = m[it]?.step, error = m[it]?.error) } }

    private fun persist() {
        stateFile.writeText(json.encodeToString(Saved.serializer(), saved))
    }

    /** Installs or updates every part of [id] (parts already current are skipped unless [force]). */
    fun install(id: PluginId, force: Boolean = false) {
        if (id == PluginId.Frp && frpRuntime.state.value.running) {
            publish(id) { it.copy(error = "Stop the Browser tunnel before updating FRP.") }
            return
        }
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
        if (id == PluginId.Frp && frpRuntime.state.value.running) {
            publish(id) { it.copy(error = "Stop the Browser tunnel before removing FRP.") }
            return
        }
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
            PluginPart.Frpc -> text("https://api.github.com/repos/fatedier/frp/releases/latest").let { Regex("\"tag_name\"\\s*:\\s*\"([^\"]+)\"").find(it)?.groupValues?.get(1) } ?: FRP_VERSION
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
            PluginPart.Frpc -> installFrpc(version, progress)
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


    /** Downloads the official Android ARM64 client and verifies the release digest before extraction. */
    private fun installFrpc(version: String, progress: (Float, String) -> Unit) {
        if (abi != "arm64-v8a") throw IOException("FRP currently supports ARM64 Android phones only")
        val asset = "frp_${version.removePrefix("v")}_android_arm64.tar.gz"
        val url = "https://github.com/fatedier/frp/releases/download/$version/$asset"
        val staging = File(frpDir.path + ".new").apply { deleteRecursively(); mkdirs() }
        try {
            val archive = File(staging, asset)
            progress(0f, "Downloading official FRP $version…")
            val c = Http.get(url, "KaivoFlow", null, null, null)
            try {
                if (c.responseCode !in 200..299) throw IOException("FRP download failed (HTTP ${c.responseCode})")
                val total = c.contentLengthLong
                var got = 0L
                c.inputStream.use { input -> archive.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val n = input.read(buffer); if (n < 0) break
                        output.write(buffer, 0, n); got += n
                        if (total > 0) progress(got.toFloat() / total * 0.75f, "Downloading official FRP…")
                    }
                } }
            } finally { c.disconnect() }
            val expected = frpDigest(version, asset)
            val digest = MessageDigest.getInstance("SHA-256")
            archive.inputStream().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!MessageDigest.isEqual(expected.toByteArray(), actual.toByteArray())) throw IOException("FRP checksum verification failed; download discarded")
            progress(0.8f, "Verifying and extracting FRP…")
            val binary = File(staging, "frpc")
            extractTarGzEntry(archive, "frpc", binary)
            archive.delete()
            if (binary.length() < 5_000_000) throw IOException("FRP client binary is incomplete")
            binary.setExecutable(true, true)
            if (!validFrpcBinary(binary)) throw IOException("FRP client is not a valid Android ARM64 executable")
            val backup = File(frpDir.path + ".old").apply { deleteRecursively() }
            if (frpDir.exists() && !frpDir.renameTo(backup)) throw IOException("Could not stage the previous FRP version")
            if (!staging.renameTo(frpDir)) {
                if (backup.exists()) backup.renameTo(frpDir)
                throw IOException("Could not activate the verified FRP plugin")
            }
            backup.deleteRecursively()
            progress(1f, "FRP $version installed and verified")
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    /** Checks ELF magic, 64-bit little-endian format and the AArch64 machine id before trusting the plugin. */
    private fun validFrpcBinary(file: File): Boolean {
        if (!file.isFile || file.length() < 5_000_000 || !file.canExecute()) return false
        val header = ByteArray(20)
        val read = runCatching {
            file.inputStream().use { input ->
                var count = 0
                while (count < header.size) {
                    val n = input.read(header, count, header.size - count)
                    if (n < 0) break
                    count += n
                }
                count
            }
        }.getOrNull() ?: return false
        if (read < 20 || header[0] != 0x7f.toByte() || header[1] != 'E'.code.toByte() ||
            header[2] != 'L'.code.toByte() || header[3] != 'F'.code.toByte() ||
            header[4] != 2.toByte() || header[5] != 1.toByte()) return false
        val machine = (header[18].toInt() and 0xff) or ((header[19].toInt() and 0xff) shl 8)
        return machine == 183 // EM_AARCH64
    }

    /** GitHub's release API publishes per-asset SHA-256 digests. Unknown releases fail closed. */
    private fun frpDigest(version: String, asset: String): String {
        if (version == FRP_VERSION) return FRP_0721_ANDROID_ARM64_SHA256
        val body = text("https://api.github.com/repos/fatedier/frp/releases/tags/$version")
        val root = json.parseToJsonElement(body).jsonObject
        val assets = root["assets"] as? kotlinx.serialization.json.JsonArray ?: throw IOException("FRP release has no assets")
        val item = assets.firstOrNull { (it as? kotlinx.serialization.json.JsonObject)?.get("name")?.toString()?.trim('"') == asset } as? kotlinx.serialization.json.JsonObject
            ?: throw IOException("Official FRP Android ARM64 asset not found")
        val digest = item["digest"]?.toString()?.trim('"') ?: throw IOException("GitHub did not provide a SHA-256 digest for this FRP release")
        return digest.removePrefix("sha256:").also { if (!it.matches(Regex("[a-fA-F0-9]{64}"))) throw IOException("Invalid FRP release digest") }
    }

    /** Minimal streaming TAR reader: extracts only the exact frpc regular-file entry. */
    private fun extractTarGzEntry(archive: File, wanted: String, destination: File) {
        GZIPInputStream(BufferedInputStream(archive.inputStream())).use { input ->
            val header = ByteArray(512)
            while (true) {
                var offset = 0
                while (offset < 512) { val n = input.read(header, offset, 512 - offset); if (n < 0) break; offset += n }
                if (offset == 0 || offset < 512) break
                if (header.all { it == 0.toByte() }) break
                val name = header.copyOfRange(0, 100).toString(Charsets.US_ASCII).substringBefore('\u0000')
                val prefix = header.copyOfRange(345, 500).toString(Charsets.US_ASCII).substringBefore('\u0000')
                val fullName = if (prefix.isBlank()) name else "$prefix/$name"
                val sizeText = header.copyOfRange(124, 136).toString(Charsets.US_ASCII).trim('\u0000', ' ')
                val size = sizeText.toLongOrNull(8) ?: throw IOException("Invalid FRP archive entry")
                val regular = header[156].toInt().toChar() in listOf('\u0000', '0')
                if (regular && (name == wanted || fullName.endsWith("/$wanted"))) {
                    destination.outputStream().use { out ->
                        var remaining = size
                        val buffer = ByteArray(128 * 1024)
                        while (remaining > 0) { val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt()); if (n < 0) throw IOException("Truncated FRP archive"); out.write(buffer, 0, n); remaining -= n }
                    }
                    return
                }
                var skip = size + ((512 - size % 512) % 512)
                while (skip > 0) { val n = input.skip(skip); if (n <= 0) { if (input.read() < 0) throw IOException("Truncated FRP archive"); skip-- } else skip -= n }
            }
        }
        throw IOException("FRP archive does not contain its client binary")
    }

    // endregion

    companion object {
        const val FRP_VERSION = "v0.72.1"
        private const val FRP_0721_ANDROID_ARM64_SHA256 = "a95027c8c582a26d362350f30e1162ff314fdd15bfd41a642cda9cf24fccec43"
        private const val TORRENT_MAVEN = "https://repo1.maven.org/maven2/org/libtorrent4j"
        /** Same as libtorrent4j in gradle/libs.versions.toml. */
        const val TORRENT_VERSION = "2.1.0-39"
        private const val MAVEN = "https://repo1.maven.org/maven2/io/github/junkfood02/youtubedl-android"
        private const val DEFAULT_RUNTIME = "0.18.1"
    }
}
