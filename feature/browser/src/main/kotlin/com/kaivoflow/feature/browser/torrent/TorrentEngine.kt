package com.kaivoflow.feature.browser.torrent

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.core.content.ContextCompat
import com.kaivoflow.core.browser.PluginId
import com.kaivoflow.feature.browser.data.BrowserSettingsStore
import com.kaivoflow.feature.browser.download.DownloadNotifications
import com.kaivoflow.feature.browser.download.DownloadService
import com.kaivoflow.feature.browser.plugins.PluginManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/** Where a torrent stands, as the Torrents sheet shows it. */
enum class TorrentPhase(val label: String, val active: Boolean) {
    Starting("Starting…", true),
    Metadata("Finding the files…", true),
    Checking("Checking files…", true),
    Downloading("Downloading", true),
    Sharing("Sharing", true),
    Paused("Paused", false),
    Done("Done", false),
    Failed("Failed", false),
}

data class TorrentItem(
    val hash: String,
    val name: String,
    val phase: TorrentPhase,
    val progress: Float = 0f,
    val doneBytes: Long = 0,
    val totalBytes: Long = 0,
    val downBps: Long = 0,
    val upBps: Long = 0,
    val peers: Int = 0,
    val seeds: Int = 0,
    val savePath: String,
    val addedAt: Long,
    val error: String? = null,
)

/** What adding a torrent came to. */
sealed interface TorrentAdd {
    data class Added(val name: String) : TorrentAdd
    data class Already(val name: String) : TorrentAdd
    data object NeedsPlugin : TorrentAdd
    data class Failed(val why: String) : TorrentAdd
}

/**
 * Torrents through libtorrent (the Torrent plugin). The engine itself is loaded only once the plugin is installed;
 * without it nothing here touches native code. Every libtorrent call runs on one "torrent" thread.
 *
 * Kept on disk in files/torrent: torrents.json (the list) and <infohash>.torrent once the files are known, so the
 * list survives restarts and resumes where it was (libtorrent checks the pieces already on storage).
 * A finished torrent stops (no uploading in the background) unless the person chooses to share it.
 */
@Singleton
class TorrentEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val plugins: PluginManager,
    private val settingsStore: BrowserSettingsStore,
) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "torrent").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + worker)
    private val dir = File(context.filesDir, "torrent").apply { mkdirs() }
    private val listFile = File(dir, "torrents.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Serializable
    private data class Saved(
        val hash: String,
        val name: String,
        val magnet: String? = null,
        val savePath: String,
        val addedAt: Long,
        val paused: Boolean = false,
        val done: Boolean = false,
        val error: String? = null,
    )

    private var saved: List<Saved> = runCatching { json.decodeFromString(ListSerializer(Saved.serializer()), listFile.readText()) }.getOrDefault(emptyList())
    private val _items = MutableStateFlow(saved.map(::idle))
    val items: StateFlow<List<TorrentItem>> = _items.asStateFlow()
    private var session: SessionManager? = null
    /** Finished torrents the person chose to share again (not saved: sharing stops when the app restarts). */
    private val sharing = HashSet<String>()
    @Volatile private var loadError: String? = null

    val installed: Boolean get() = plugins.isInstalled(PluginId.Torrent)
    /** Something is downloading or sharing (keeps the download service alive). */
    val hasActive: Boolean get() = _items.value.any { it.phase.active }

    init {
        scope.launch {
            // Unfinished torrents carry on after a restart.
            if (saved.any { !it.paused && !it.done && it.error == null } && installed) {
                ensure()
                keepRunning()
            }
            while (true) {
                delay(1_000)
                if (session != null) refresh()
            }
        }
    }

    // region Session

    private fun ensure(): SessionManager? {
        session?.let { return it }
        if (!installed) return null
        return runCatching {
            // The engine is the plugin's file, not a library inside the app: tell libtorrent4j where it is.
            // Newer Android refuses native code from a writable file, so the engine is made read-only first.
            plugins.torrentLibrary.setReadOnly()
            System.setProperty("libtorrent4j.jni.path", plugins.torrentLibrary.absolutePath)
            val sm = SessionManager(false)
            sm.addListener(object : AlertListener {
                override fun types(): IntArray = intArrayOf(
                    AlertType.ADD_TORRENT.swig(), AlertType.METADATA_RECEIVED.swig(),
                    AlertType.TORRENT_FINISHED.swig(), AlertType.TORRENT_ERROR.swig(),
                )
                override fun alert(alert: Alert<*>) { scope.launch { onAlert(alert) } }
            })
            val pack = SettingsPack().activeDownloads(4).connectionsLimit(200)
            pack.setEnableDht(true)
            sm.start(SessionParams(pack))
            session = sm
            loadError = null
            saved.forEach { restore(sm, it) }
            sm
        }.onFailure { e ->
            loadError = e.message ?: e.javaClass.simpleName
            session = null
        }.getOrNull()
    }

    private fun restore(sm: SessionManager, s: Saved) {
        runCatching {
            val save = File(s.savePath).apply { mkdirs() }
            val file = File(dir, "${s.hash}.torrent")
            when {
                file.length() > 0 -> sm.download(TorrentInfo(file), save)
                s.magnet != null -> sm.download(s.magnet, save, torrent_flags_t())
            }
        }
    }

    private fun handle(hash: String): TorrentHandle? = session?.find(Sha1Hash.parseHex(hash))?.takeIf { it.isValid }

    private fun stop(th: TorrentHandle) {
        th.unsetFlags(TorrentFlags.AUTO_MANAGED)
        th.pause()
    }

    private fun onAlert(alert: Alert<*>) {
        val th = (alert as? TorrentAlert<*>)?.handle()?.takeIf { it.isValid } ?: return
        val hash = th.infoHash().toHex()
        val s = saved.firstOrNull { it.hash == hash } ?: return
        when (alert.type()) {
            // Paused and finished ones come back stopped, as they were left.
            AlertType.ADD_TORRENT -> if (s.paused || s.done && !sharing.contains(hash)) stop(th)
            AlertType.METADATA_RECEIVED -> runCatching {
                val ti = th.torrentFile() ?: return
                // Keep the .torrent itself, so a restart does not have to find the files again.
                val atp = AddTorrentParams().apply { torrentInfo = ti }
                File(dir, "$hash.torrent").writeBytes(org.libtorrent4j.Vectors.byte_vector2bytes(org.libtorrent4j.swig.libtorrent.write_torrent_file_buf_ex(atp.swig())))
                change(hash) { it.copy(name = ti.name().ifBlank { it.name }) }
            }
            AlertType.TORRENT_FINISHED -> if (!s.done) {
                change(hash) { it.copy(done = true) }
                stop(th)
                DownloadNotifications.torrentDone(context, saved.firstOrNull { it.hash == hash }?.name ?: s.name, runCatching { th.status().totalWanted() }.getOrDefault(0))
            }
            AlertType.TORRENT_ERROR -> {
                val e = (alert as TorrentErrorAlert).error()
                change(hash) { it.copy(error = e.message?.takeIf { m -> m.isNotBlank() } ?: "Error ${e.value}") }
                stop(th)
            }
            else -> Unit
        }
        refresh()
    }

    private fun refresh() {
        _items.value = saved.map { s ->
            val th = handle(s.hash) ?: return@map idle(s)
            val st = runCatching { th.status() }.getOrNull() ?: return@map idle(s)
            val phase = when {
                s.error != null -> TorrentPhase.Failed
                s.paused -> TorrentPhase.Paused
                s.done -> if (s.hash in sharing) TorrentPhase.Sharing else TorrentPhase.Done
                else -> when (st.state()) {
                    TorrentStatus.State.DOWNLOADING_METADATA -> TorrentPhase.Metadata
                    TorrentStatus.State.CHECKING_FILES, TorrentStatus.State.CHECKING_RESUME_DATA -> TorrentPhase.Checking
                    TorrentStatus.State.FINISHED, TorrentStatus.State.SEEDING -> TorrentPhase.Done
                    else -> TorrentPhase.Downloading
                }
            }
            val total = st.totalWanted()
            TorrentItem(
                hash = s.hash,
                name = st.name()?.takeIf { it.isNotBlank() } ?: s.name,
                phase = phase,
                progress = if (s.done) 1f else st.progress(),
                doneBytes = if (s.done) total else st.totalWantedDone(),
                totalBytes = total,
                downBps = if (phase.active) st.downloadPayloadRate().toLong() else 0,
                upBps = if (phase.active) st.uploadPayloadRate().toLong() else 0,
                peers = st.numPeers(),
                seeds = st.numSeeds(),
                savePath = s.savePath,
                addedAt = s.addedAt,
                error = s.error,
            )
        }
    }

    private fun idle(s: Saved) = TorrentItem(
        hash = s.hash, name = s.name,
        phase = when {
            s.error != null -> TorrentPhase.Failed
            s.done -> TorrentPhase.Done
            s.paused -> TorrentPhase.Paused
            else -> TorrentPhase.Starting
        },
        progress = if (s.done) 1f else 0f,
        savePath = s.savePath, addedAt = s.addedAt, error = s.error,
    )

    private fun change(hash: String, edit: (Saved) -> Saved) {
        saved = saved.map { if (it.hash == hash) edit(it) else it }
        persist()
    }

    private fun persist() {
        runCatching {
            val tmp = File(dir, "torrents.json.tmp")
            tmp.writeText(json.encodeToString(ListSerializer(Saved.serializer()), saved))
            if (!tmp.renameTo(listFile)) { listFile.delete(); tmp.renameTo(listFile) }
        }
    }

    // endregion

    // region Adding

    /** Download/<folder>/Torrents, or the app's own download folder when the shared one cannot be written. */
    private fun saveDir(): File {
        val folder = settingsStore.settings.value.downloadFolder.trim('/').ifBlank { "KaivoFlow" }
        @Suppress("DEPRECATION")
        val shared = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "$folder/Torrents")
        val ok = runCatching { shared.mkdirs(); shared.isDirectory && File(shared, ".kaivo-probe").let { p -> p.writeText(""); p.delete() } }.getOrDefault(false)
        return if (ok) shared else File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "Torrents").apply { mkdirs() }
    }

    suspend fun addMagnet(uri: String): TorrentAdd = withContext(worker) {
        if (!installed) return@withContext TorrentAdd.NeedsPlugin
        val sm = ensure() ?: return@withContext TorrentAdd.Failed("The torrent engine could not start: ${loadError ?: "unknown error"}")
        runCatching {
            val params = AddTorrentParams.parseMagnetUri(uri)
            val hash = params.infoHashes.best.toHex()
            val name = params.name?.takeIf { it.isNotBlank() } ?: displayName(uri) ?: "Torrent ${hash.take(8)}"
            saved.firstOrNull { it.hash == hash }?.let { return@runCatching TorrentAdd.Already(it.name) }
            val save = saveDir()
            saved = saved + Saved(hash, name, uri, save.absolutePath, System.currentTimeMillis())
            persist()
            sm.download(uri, save, torrent_flags_t())
            keepRunning()
            refresh()
            TorrentAdd.Added(name)
        }.getOrElse { TorrentAdd.Failed(it.message ?: "This magnet link could not be read") }
    }

    suspend fun addTorrentFile(bytes: ByteArray): TorrentAdd = withContext(worker) {
        if (!installed) return@withContext TorrentAdd.NeedsPlugin
        val sm = ensure() ?: return@withContext TorrentAdd.Failed("The torrent engine could not start: ${loadError ?: "unknown error"}")
        runCatching {
            val ti = TorrentInfo(bytes)
            val hash = ti.infoHash().toHex()
            saved.firstOrNull { it.hash == hash }?.let { return@runCatching TorrentAdd.Already(it.name) }
            File(dir, "$hash.torrent").writeBytes(bytes)
            val save = saveDir()
            val name = ti.name().ifBlank { "Torrent ${hash.take(8)}" }
            saved = saved + Saved(hash, name, null, save.absolutePath, System.currentTimeMillis())
            persist()
            sm.download(ti, save)
            keepRunning()
            refresh()
            TorrentAdd.Added(name)
        }.getOrElse { TorrentAdd.Failed(it.message ?: "This is not a valid .torrent file") }
    }

    private fun displayName(magnet: String): String? = Regex("[?&]dn=([^&]+)").find(magnet)?.groupValues?.get(1)
        ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }

    // endregion

    // region Controls

    fun pause(hash: String) = scope.launch {
        change(hash) { it.copy(paused = true) }
        sharing.remove(hash)
        handle(hash)?.let(::stop)
        refresh()
    }

    /** Resumes a paused one; a finished one starts sharing; a failed one tries again. */
    fun resume(hash: String) = scope.launch {
        val s = saved.firstOrNull { it.hash == hash } ?: return@launch
        if (ensure() == null) return@launch
        change(hash) { it.copy(paused = false, error = null) }
        if (s.done) sharing += hash
        handle(hash)?.let { th ->
            th.setFlags(TorrentFlags.AUTO_MANAGED)
            th.resume()
        } ?: session?.let { restore(it, s) }
        keepRunning()
        refresh()
    }

    fun pauseAll() = scope.launch {
        saved.filter { !it.paused && (!it.done || it.hash in sharing) }.forEach { s ->
            change(s.hash) { it.copy(paused = !it.done) }
            sharing.remove(s.hash)
            handle(s.hash)?.let(::stop)
        }
        refresh()
    }

    /** Takes a torrent off the list; with [deleteFiles] its downloaded files go too. */
    fun remove(hash: String, deleteFiles: Boolean) = scope.launch {
        handle(hash)?.let { th -> runCatching { if (deleteFiles) session?.remove(th, SessionHandle.DELETE_FILES) else session?.remove(th) } }
        File(dir, "$hash.torrent").delete()
        sharing.remove(hash)
        saved = saved.filterNot { it.hash == hash }
        persist()
        refresh()
        if (session == null) _items.value = saved.map(::idle)
    }

    private fun keepRunning() {
        if (DownloadService.running) return
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
    }

    // endregion
}
