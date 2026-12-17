package com.kaivoflow.feature.browser.scripts

import android.content.Context
import android.util.Base64
import android.webkit.WebResourceResponse
import com.kaivoflow.core.browser.DownloadStatus
import com.kaivoflow.core.browser.MediaKind
import com.kaivoflow.core.browser.MediaSniffer
import com.kaivoflow.core.browser.SiteScript
import com.kaivoflow.feature.browser.data.BrowserSettingsStore
import com.kaivoflow.feature.browser.download.DownloadEngine
import com.kaivoflow.feature.browser.download.DownloadOutput
import com.kaivoflow.feature.browser.download.NewDownload
import com.kaivoflow.feature.browser.engine.BrowserEngine
import com.kaivoflow.feature.browser.engine.ScriptCallbacks
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs site scripts: injects the matching ones when a page loads, and plays the "extension background" for them —
 * downloads go through KaivoFlow's own multi-part engine (into Download/KaivoFlow/<script folder>/…) with live
 * progress sent back to the script, so its own animated progress UI keeps working.
 */
@Singleton
class ScriptHost @Inject constructor(
    @ApplicationContext private val context: Context,
    val store: ScriptStore,
    private val engine: BrowserEngine,
    private val downloads: DownloadEngine,
    private val settingsStore: BrowserSettingsStore,
) : ScriptCallbacks {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** The tab the RPA studio is recording in, if any; [recordingScript] (its recorder) is injected into its pages. */
    @Volatile var recordingTab: String? = null
    @Volatile var recordingScript: String? = null

    private data class Active(val tabId: String, val portId: String, val fileName: String, val rid: String)
    private val active = ConcurrentHashMap<String, Active>() // download id -> who asked

    init {
        engine.siteScripts = this
        // The bundled social downloader (X, Instagram, Reddit) is installed once, ready to edit or turn off.
        scope.launch {
            // An earlier build installed it under the example extension's name: replace it.
            store.scripts.value.filter { it.source == "pack:omnisaver" }.forEach { store.delete(it.id) }
            // Install, or refresh when the bundled pack is newer (keeps each script's on/off choice).
            val revFile = java.io.File(context.filesDir, "browser/scripts/.pack_${SOCIAL_PACK}_rev")
            val installedRev = runCatching { revFile.readText().trim().toInt() }.getOrDefault(0)
            if (!store.hasPack(SOCIAL_PACK) || installedRev < SOCIAL_PACK_REVISION) runCatching {
                val wasOff = store.scripts.value.filter { it.source == "pack:$SOCIAL_PACK" && !it.enabled }.map { it.name }.toSet()
                store.installAssetPack(SOCIAL_PACK).scripts.forEach { s -> if (s.name in wasOff) store.setEnabled(s.id, false) }
                revFile.parentFile?.mkdirs(); revFile.writeText(SOCIAL_PACK_REVISION.toString())
            }
            // Pack scripts save into the global download folder, not a folder named after the pack.
            store.scripts.value.filter { it.source == "pack:$SOCIAL_PACK" && it.downloadFolder.isNotBlank() }.forEach { store.update(it.copy(downloadFolder = "")) }
            moveOldUserScripts()
        }
    }

    /** Scripts an older build kept in Browser settings move into Site scripts once, keeping their pages and on/off. */
    private fun moveOldUserScripts() {
        val old = settingsStore.settings.value.userScripts
        if (old.isEmpty()) return
        old.forEach { us ->
            runCatching {
                val code = if (Regex("//\\s*==UserScript==").containsMatchIn(us.code)) us.code else buildString {
                    appendLine("// ==UserScript==")
                    appendLine("// @name     ${us.name.lines().first().ifBlank { "My script" }}")
                    us.matches.ifEmpty { listOf("*") }.forEach { appendLine("// @match    $it") }
                    us.excludes.forEach { appendLine("// @exclude  $it") }
                    appendLine("// ==/UserScript==")
                    appendLine()
                    append(us.code)
                }
                val s = store.addCode(code, us.name, source = "moved")
                if (!us.enabled) store.setEnabled(s.id, false)
            }
        }
        settingsStore.update { it.copy(userScripts = emptyList()) }
    }

    fun scriptsFor(url: String?): List<SiteScript> = if (url == null) emptyList() else store.scripts.value.filter { it.appliesTo(url) }

    // region ScriptCallbacks

    override fun injectionsFor(tabId: String, url: String): List<String> {
        val out = mutableListOf<String>()
        val settings = settingsStore.settings.value
        // A script hands the engine one file at a time; the engine itself splits that file over many connections.
        val parallel = 1
        if (settings.siteScriptsEnabled) {
            scriptsFor(url).forEach { s ->
                val code = s.js.mapNotNull { store.read(s, it) }.joinToString("\n;\n")
                if (code.isBlank()) return@forEach
                val css = s.css.mapNotNull { store.read(s, it) }.joinToString("\n")
                out += ScriptRuntime.injection(s, code, css, store.storage(s.id), parallel)
            }
        }
        if (recordingTab == tabId) recordingScript?.let { out += it }
        return out
    }

    override fun onStorage(scriptId: String, json: String) { scope.launch { store.saveStorage(scriptId, json) } }

    override fun onPortMessage(tabId: String, scriptId: String, portId: String, name: String, json: String) {
        val msg = runCatching { JSONObject(json) }.getOrNull() ?: return
        val action = msg.optString("action")
        val type = msg.optString("type")
        val rid = msg.optString("rid")
        when {
            type == "PING" -> reply(tabId, portId, JSONObject().put("type", "PONG"))
            // Scripts written for a desktop download manager get KaivoFlow's own multi-part engine in its place.
            action == "PROBE_NEAT" || action == "CHECK_ENGINES" -> reply(tabId, portId, JSONObject().put("type", "NEAT_STATUS").put("available", true).put("neat", true))
            action == "DOWNLOAD_FILE" || action == "DOWNLOAD_WITH_NEAT" -> startDownload(tabId, scriptId, portId, msg)
            action == "CANCEL_DOWNLOAD" -> {
                val file = msg.optString("filename")
                val ids = active.filter { (_, a) -> a.portId == portId && (file.isBlank() || a.fileName == file) }.keys
                ids.forEach { id -> active.remove(id); downloads.remove(id, deleteFile = true) }
                reply(tabId, portId, JSONObject().put("type", "CANCELED").put("filename", file))
            }
            action == "PAUSE_DOWNLOAD" -> active.filter { it.value.portId == portId }.keys.forEach { downloads.pause(it); reply(tabId, portId, JSONObject().put("type", "PAUSED").put("downloadId", it)) }
            action == "RESUME_DOWNLOAD" -> active.filter { it.value.portId == portId }.keys.forEach { downloads.resume(it); reply(tabId, portId, JSONObject().put("type", "RESUMED").put("downloadId", it)) }
            action == "FETCH" -> scope.launch {
                val text = runCatching { fetchText(msg.optString("url"), tabId) }
                reply(tabId, portId, JSONObject().put("type", if (text.isSuccess) "FETCHED" else "ERROR").put("rid", rid).put("text", text.getOrNull()).put("error", text.exceptionOrNull()?.message))
            }
            action == "__DISCONNECT" -> Unit
        }
    }

    override fun onBlob(tabId: String, scriptId: String, portId: String, fileName: String, folder: String, dataUrl: String, rid: String) {
        scope.launch {
            val result = runCatching {
                val mime = dataUrl.substringAfter("data:").substringBefore(';').ifBlank { "application/octet-stream" }
                val bytes = Base64.decode(dataUrl.substringAfter(','), Base64.DEFAULT)
                val dir = folderFor(scriptId, folder)
                val name = MediaSniffer.sanitize(fileName.substringAfterLast('/').ifBlank { "file" })
                val (uri, path, actual) = DownloadOutput.create(context, dir, name, mime)
                DownloadOutput.open(context, uri, path).use { it.write(0, bytes, bytes.size) }
                DownloadOutput.publish(context, uri)
                "$dir/$actual" to bytes.size
            }
            result.onSuccess { (full, size) -> reply(tabId, portId, JSONObject().put("type", "COMPLETE").put("filename", fileName).put("rid", rid).put("fullPath", full).put("bytesReceived", size).put("totalBytes", size).put("percent", 100).put("state", "complete")) }
                .onFailure { reply(tabId, portId, JSONObject().put("type", "ERROR").put("filename", fileName).put("rid", rid).put("error", it.message ?: "Couldn't save")) }
        }
    }

    override fun assetUrl(scriptId: String, path: String): String {
        val s = store.scripts.value.firstOrNull { it.id == scriptId } ?: return ""
        val bytes = store.readBytes(s, path)
        if (bytes != null && bytes.size < 300_000) {
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.').lowercase()) ?: if (path.endsWith(".svg")) "image/svg+xml" else "application/octet-stream"
            return "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
        return "https://${ScriptCallbacks.ASSET_HOST}/$scriptId/${path.trimStart('/')}"
    }

    override fun asset(url: String): WebResourceResponse? {
        val rest = url.substringAfter(ScriptCallbacks.ASSET_HOST + "/")
        val s = store.scripts.value.firstOrNull { it.id == rest.substringBefore('/') } ?: return null
        val path = rest.substringAfter('/')
        val bytes = store.readBytes(s, path) ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.').lowercase()) ?: "application/octet-stream"
        return WebResourceResponse(mime, "utf-8", 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(bytes))
    }

    // endregion

    /** Sends {clickaction:true} to the page's scripts, like pressing the extension's toolbar button. */
    fun runAction(tabId: String, done: (Int) -> Unit) {
        engine.evaluate(tabId, ScriptRuntime.broadcast("""{"clickaction":true}""")) { r -> done(r?.trim('"')?.toIntOrNull() ?: 0) }
    }

    /**
     * Where a script's file goes: the browser's download folder (Browser settings › Downloads), then the folder the
     * script or the person picked in its own dialog (for example "x_username"). A script can add its own top folder
     * only when the person typed one in the script's settings.
     */
    private fun folderFor(scriptId: String, folder: String): String {
        val s = store.scripts.value.firstOrNull { it.id == scriptId }
        val base = settingsStore.settings.value.downloadFolder.trim('/').ifBlank { "KaivoFlow" }
        val own = s?.downloadFolder?.trim()?.takeIf { it.isNotBlank() }?.let(MediaSniffer::sanitize)
        val sub = folder.split('/', '\\').filter { it.isNotBlank() && it != ".." && it != "." }.map { MediaSniffer.sanitize(it) }
        return (listOf(base) + listOfNotNull(own) + sub).joinToString("/")
    }

    private fun startDownload(tabId: String, scriptId: String, portId: String, msg: JSONObject) {
        val url = msg.optString("url")
        val fileName = msg.optString("filename").ifBlank { MediaSniffer.fileName(url) }
        val rid = msg.optString("rid")
        if (!url.startsWith("http")) { reply(tabId, portId, JSONObject().put("type", "ERROR").put("filename", fileName).put("rid", rid).put("error", "Unsupported address")); return }
        main.post {
            val pageUrl = engine.urlOf(tabId)
            // A file name with folders in it ("user/photo.jpg") keeps them under the script's folder.
            val subFromName = fileName.replace('\\', '/').substringBeforeLast('/', "")
            val leaf = MediaSniffer.sanitize(fileName.replace('\\', '/').substringAfterLast('/'))
            val folder = folderFor(scriptId, listOf(msg.optString("folder"), subFromName).filter { it.isNotBlank() }.joinToString("/"))
            val id = downloads.enqueue(NewDownload(
                url = url, fileName = leaf, kind = MediaSniffer.kindOf(leaf) ?: MediaKind.Other, mime = null,
                referer = pageUrl, userAgent = engine.userAgentOf(tabId), cookies = engine.cookieFor(url), pageUrl = pageUrl,
                isStream = url.substringBefore('?').endsWith(".m3u8", true), folder = folder,
            ))
            active[id] = Active(tabId, portId, fileName, rid)
            watch(id, folder)
        }
    }

    /** Streams progress to the script until the file finishes, like Chrome's downloads API would. */
    private fun watch(id: String, folder: String) {
        scope.launch {
            var lastBytes = 0L
            var lastTime = System.currentTimeMillis()
            // A file that sits at the same size while "downloading" is restarted, then given up on, so a batch
            // that waits for each file never hangs on one.
            var movedAt = lastTime
            var movedBytes = -1L
            var restarts = 0
            while (isActive) {
                delay(400)
                val a = active[id] ?: return@launch
                val t = downloads.tasks.value.firstOrNull { it.id == id }
                if (t == null) { active.remove(id); reply(a.tabId, a.portId, JSONObject().put("type", "CANCELED").put("filename", a.fileName).put("rid", a.rid)); return@launch }
                val now = System.currentTimeMillis()
                val bytes = t.downloadedBytes
                val speed = downloads.speeds.value[id] ?: if (now > lastTime) ((bytes - lastBytes) * 1000 / (now - lastTime)) else 0
                lastBytes = bytes; lastTime = now
                val total = if (t.totalBytes > 0) t.totalBytes else 0
                if (t.status != DownloadStatus.Downloading || bytes != movedBytes) { movedBytes = bytes; movedAt = now }
                else if (now - movedAt > STALL_MS) {
                    movedAt = now
                    if (restarts++ < 2) { downloads.pause(id); downloads.resume(id) }
                    else {
                        active.remove(id)
                        downloads.pause(id)
                        reply(a.tabId, a.portId, JSONObject().put("type", "ERROR").put("filename", a.fileName).put("rid", a.rid).put("error", "The server stopped sending this file"))
                        return@launch
                    }
                }
                when (t.status) {
                    DownloadStatus.Completed -> {
                        active.remove(id)
                        reply(a.tabId, a.portId, JSONObject().put("type", "COMPLETE").put("filename", a.fileName).put("rid", a.rid).put("downloadId", id)
                            .put("fullPath", "$folder/${t.fileName}").put("bytesReceived", t.totalBytes).put("totalBytes", t.totalBytes).put("percent", 100).put("state", "complete"))
                        return@launch
                    }
                    DownloadStatus.Failed -> {
                        active.remove(id)
                        reply(a.tabId, a.portId, JSONObject().put("type", "ERROR").put("filename", a.fileName).put("rid", a.rid).put("error", t.error ?: "Download failed"))
                        return@launch
                    }
                    else -> reply(a.tabId, a.portId, JSONObject().put("type", "PROGRESS").put("filename", a.fileName).put("rid", a.rid).put("downloadId", id)
                        .put("bytesReceived", bytes).put("totalBytes", total).put("speed", speed).put("percent", if (total > 0) (bytes * 100 / total).toInt() else 0).put("state", "in_progress"))
                }
            }
        }
    }

    private suspend fun fetchText(url: String, tabId: String): String = withContext(Dispatchers.IO) {
        val ua = withContext(Dispatchers.Main) { engine.userAgentOf(tabId) }
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            conn.connectTimeout = 15_000; conn.readTimeout = 20_000
            ua?.let { conn.setRequestProperty("User-Agent", it) }
            engine.cookieFor(url)?.let { conn.setRequestProperty("Cookie", it) }
            conn.inputStream.use { it.readBytes().decodeToString() }.take(5_000_000)
        } finally { conn.disconnect() }
    }

    private fun reply(tabId: String, portId: String, msg: JSONObject) {
        main.post { engine.evaluate(tabId, ScriptRuntime.dispatch(portId, msg.toString())) }
    }


    companion object {
        const val SOCIAL_PACK = "social"
        /** Bump when the bundled scripts change, so installed copies are refreshed. */
        const val SOCIAL_PACK_REVISION = 8
        /** How long a file may download without a single new byte before it is restarted. */
        private const val STALL_MS = 40_000L
    }
}
