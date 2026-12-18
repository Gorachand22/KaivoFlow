package com.kaivoflow.feature.browser.plugins

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kaivoflow.core.browser.BearChoice
import com.kaivoflow.core.browser.BearInfo
import com.kaivoflow.core.browser.MediaKind
import com.kaivoflow.core.browser.MediaSniffer
import com.kaivoflow.core.browser.PluginId
import com.kaivoflow.feature.browser.data.BrowserSettingsStore
import com.kaivoflow.feature.browser.download.DownloadEngine
import com.kaivoflow.feature.browser.download.NewDownload
import com.kaivoflow.feature.browser.mcp.BrowserMcpAccessStore
import com.kaivoflow.feature.browser.mcp.BrowserMcpOAuthStore
import com.kaivoflow.feature.browser.mcp.BrowserMcpPermissionMode
import com.kaivoflow.feature.browser.mcp.BrowserMcpServer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The page the person is on, handed to Bear so it reads the page as the browser sees it (signed in). */
data class BearContext(val url: String, val title: String?, val cookies: String?, val userAgent: String?, val incognitoCookies: Boolean = false)

data class BrowserMcpAccessUi(
    val tokenConfigured: Boolean = false,
    val enabledGroups: Int = 0,
    val permissionMode: BrowserMcpPermissionMode = BrowserMcpPermissionMode.ASK,
)

data class BearUi(
    val url: String = "",
    val loading: Boolean = false,
    val info: BearInfo? = null,
    val error: String? = null,
    /** Choice keys already sent to the downloads list. */
    val started: Set<String> = emptySet(),
    /** The name files are saved under (the title, editable). */
    val name: String = "",
    val thumb: androidx.compose.ui.graphics.ImageBitmap? = null,
    /** Read the page signed in, with the browser's cookies for that site. */
    val useLogin: Boolean = true,
    /** What Bear is doing now, shown while it works. */
    val step: String? = null,
)

@HiltViewModel
class PluginsViewModel @Inject constructor(
    val plugins: PluginManager,
    private val bear: Bear,
    private val downloads: DownloadEngine,
    private val settingsStore: BrowserSettingsStore,
    private val frpConfigStore: FrpConfigStore,
    private val frpRuntimeStore: FrpRuntimeStore,
    private val browserMcpAccess: BrowserMcpAccessStore,
    private val browserMcpOAuth: BrowserMcpOAuthStore,
    private val browserMcpServer: BrowserMcpServer,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {
    val states: StateFlow<Map<PluginId, PluginState>> = plugins.states
    val settings = settingsStore.settings
    private val _frpConfig = MutableStateFlow(frpConfigStore.read())
    val frpConfig: StateFlow<FrpConfig> = _frpConfig.asStateFlow()
    val frpRuntime = frpRuntimeStore.state
    private val _browserMcpAccess = MutableStateFlow(browserMcpAccessUi())
    val browserMcpAccessState: StateFlow<BrowserMcpAccessUi> = _browserMcpAccess.asStateFlow()
    val oauthClients: StateFlow<List<BrowserMcpOAuthStore.OAuthClientSummary>> = browserMcpOAuth.clientSummaries

    private val _bear = MutableStateFlow(BearUi())
    val bearUi: StateFlow<BearUi> = _bear.asStateFlow()
    private var lookJob: Job? = null
    private var context: BearContext? = null

    init {
        plugins.checkForUpdates(autoUpdate = settings.value.bearAutoUpdate)
    }

    private fun browserMcpAccessUi() = BrowserMcpAccessUi(
        tokenConfigured = browserMcpAccess.hasToken,
        enabledGroups = browserMcpAccess.enabledGroups().size,
        permissionMode = browserMcpAccess.currentPermissionMode(),
    )

    fun setBrowserMcpPermissionMode(mode: BrowserMcpPermissionMode) {
        browserMcpAccess.setPermissionMode(mode)
        _browserMcpAccess.value = browserMcpAccessUi()
    }

    fun revokeOAuthClient(clientId: String) {
        browserMcpOAuth.revokeClient(clientId)
        _browserMcpAccess.value = browserMcpAccessUi()
    }

    fun createBrowserMcpToken(): String = browserMcpAccess.createToken().also {
        browserMcpServer.refresh()
        _browserMcpAccess.value = browserMcpAccessUi()
    }

    fun rotateBrowserMcpToken(): String = browserMcpAccess.rotateToken().also {
        browserMcpServer.refresh()
        _browserMcpAccess.value = browserMcpAccessUi()
    }

    fun revokeBrowserMcpToken() {
        browserMcpAccess.revokeToken()
        browserMcpServer.refresh()
        _browserMcpAccess.value = browserMcpAccessUi()
    }

    fun install(id: PluginId) = plugins.install(id)
    fun update(id: PluginId) = plugins.install(id)
    fun remove(id: PluginId) {
        if (id == PluginId.Frp) {
            stopFrp()
            viewModelScope.launch {
                kotlinx.coroutines.delay(1_500)
                plugins.remove(id)
                frpConfigStore.clear()
                _frpConfig.value = FrpConfig()
            }
        } else plugins.remove(id)
    }
    fun cancel(id: PluginId) = plugins.cancel(id)
    fun checkNow() = plugins.checkForUpdates(force = true, autoUpdate = settings.value.bearAutoUpdate)
    fun setAutoUpdate(on: Boolean) = settingsStore.update { it.copy(bearAutoUpdate = on) }

    private var testJob: Job? = null

    /** Validates the form, verifies FRPC's config parser, then checks the server TCP endpoint. */
    fun saveAndTestFrp(config: FrpConfig) {
        testJob?.cancel()
        testJob = viewModelScope.launch {
            val wasRunning = frpRuntimeStore.state.value.running
            if (wasRunning) {
                stopFrp()
                kotlinx.coroutines.delay(450)
            }
            frpRuntimeStore.update(false, false, "Testing connection…")
            runCatching {
                kotlinx.coroutines.withTimeout(18_000L) {
                    withContext(Dispatchers.IO) {
                        require(plugins.isInstalled(PluginId.Frp)) { "Install the FRP Tunnel plugin first." }
                        val candidate = frpConfigStore.validate(config)
                        val file = File(appContext.filesDir, "browser-mcp/frp/frpc.toml")
                        val checkLog = File(appContext.cacheDir, "frpc-verify.log")
                        try {
                            frpConfigStore.writeToml(candidate, file, persist = false)
                            val process = ProcessBuilder(
                                plugins.linker, plugins.frpcFile.absolutePath,
                                "verify", "-c", file.absolutePath,
                            ).directory(plugins.frpDir).redirectErrorStream(true).redirectOutput(checkLog).start()
                            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                                process.destroyForcibly()
                                throw IllegalStateException("FRP config check timed out.")
                            }
                            val output = checkLog.takeIf { it.exists() }?.readText()?.take(1200).orEmpty()
                                .replace(candidate.authToken, "[redacted]")
                            if (process.exitValue() != 0) {
                                throw IllegalArgumentException("FRP rejected this configuration: ${output.lineSequence().lastOrNull().orEmpty()}")
                            }
                            Socket().use { socket -> socket.connect(InetSocketAddress(candidate.serverAddress, candidate.serverPort.toInt()), 5000) }
                            Socket().use { socket -> socket.connect(InetSocketAddress(candidate.domain, 443), 5000) }
                            frpConfigStore.save(candidate)
                        } finally {
                            file.delete()
                            checkLog.delete()
                        }
                    }
                }
            }.onSuccess {
                frpRuntimeStore.log("Configuration verified. FRP server and public domain are reachable.")
                frpRuntimeStore.update(false, false, "Ready to connect")
                _frpConfig.value = frpConfigStore.read()
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                frpRuntimeStore.log("Test failed: ${error.message ?: "Connection error"}")
                _frpConfig.value = frpConfigStore.read()
                frpRuntimeStore.update(false, false, "Setup needs attention")
            }
        }
    }

    fun startFrp() {
        frpRuntimeStore.update(true, false, "Starting…")
        val intent = Intent().setClassName(appContext, "com.kaivoflow.app.BrowserFrpService").setAction("com.kaivoflow.app.action.START_BROWSER_FRP")
        runCatching { ContextCompat.startForegroundService(appContext, intent) }
            .onFailure { frpRuntimeStore.log("Could not start tunnel: ${it.message}") }
    }

    fun stopFrp() {
        frpRuntimeStore.update(false, false, "Stopping…")
        val intent = Intent().setClassName(appContext, "com.kaivoflow.app.BrowserFrpService")
        runCatching { appContext.stopService(intent) }
            .onFailure { frpRuntimeStore.log("Could not stop tunnel: ${it.message}") }
    }

    fun clearFrpLogs() = frpRuntimeStore.clearLogs()

    /** Opens Bear on a page; looks right away when Bear is installed and [auto]. */
    fun open(ctx: BearContext, auto: Boolean) {
        context = ctx
        if (_bear.value.url != ctx.url) _bear.value = BearUi(url = ctx.url)
        if (auto && bear.ready && _bear.value.info == null && !_bear.value.loading && ctx.url.startsWith("http")) look(ctx.url)
    }

    fun setUrl(url: String) = _bear.update { it.copy(url = url) }
    fun setName(name: String) = _bear.update { it.copy(name = name) }
    fun setUseLogin(on: Boolean) { _bear.update { it.copy(useLogin = on) }; if (_bear.value.info != null || _bear.value.error != null) look() }

    fun look(url: String = _bear.value.url, playlist: Boolean = false) {
        val target = url.trim().let { if (it.startsWith("http")) it else "https://$it" }
        val ctx = context
        val useLogin = _bear.value.useLogin
        // The browser's own cookies for the link's site: Bear sees the page signed in, as the person does.
        val cookies = if (!useLogin || ctx?.incognitoCookies == true) null else runCatching { android.webkit.CookieManager.getInstance().getCookie(target) }.getOrNull()
            ?: if (ctx != null && host(ctx.url) == host(target)) ctx.cookies else null
        // A link copied out of a page is often only served to that page (Referer), like the grabber sends it.
        val referer = ctx?.url?.takeIf { it.startsWith("http") && it != target }
        lookJob?.cancel()
        _bear.value = BearUi(url = target, loading = true, useLogin = useLogin, step = "Checking the link…")
        lookJob = viewModelScope.launch {
            runCatching {
                direct(target, ctx?.userAgent, referer, cookies) ?: run {
                    _bear.update { it.copy(step = "Bear is reading the page…") }
                    // yt-dlp knows which browser each site expects; the phone's WebView name makes sites like Instagram
                    // ask for a login. So: its own name with the browser's cookies, then as a fresh visitor, then (for
                    // cookies tied to this browser, like Cloudflare's) with the browser's own name.
                    val tries = listOfNotNull(
                        cookies to null,
                        if (cookies != null) null to null else null,
                        ctx?.userAgent?.let { cookies to it },
                    ).distinct()
                    var first: Throwable? = null
                    var found: BearInfo? = null
                    for ((i, t) in tries.withIndex()) {
                        if (i > 0) _bear.update { it.copy(step = if (t.second != null) "Trying as this browser…" else "Trying again as a new visitor…") }
                        val r = runCatching { bear.look(target, t.first, t.second, referer, playlist) }
                        r.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }
                        found = r.getOrNull()
                        if (found != null) break
                        if (first == null) first = r.exceptionOrNull()
                        // A site Bear does not know will not change its mind.
                        if (first?.message?.contains("Unsupported URL", true) == true) break
                    }
                    found ?: throw (first ?: IllegalStateException("Bear could not read this page"))
                }
            }.onSuccess { info ->
                _bear.update { it.copy(loading = false, info = info, name = MediaSniffer.sanitize(info.title.take(120)), step = null) }
                info.thumbnail?.let { loadThumb(it) }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                _bear.update { it.copy(loading = false, step = null, error = friendly(e.message)) }
            }
        }
    }

    /** A link that is a file itself (video.mkv on a file host) needs no page reading: it is offered as is. */
    private suspend fun direct(url: String, ua: String?, referer: String?, cookies: String?): BearInfo? {
        val p = com.kaivoflow.feature.browser.engine.MediaProbe.probeFull(url, ua, referer, cookies)
            ?: com.kaivoflow.feature.browser.engine.MediaProbe.probeFull(url, ua, null, cookies) ?: return null
        val mime = p.mime?.lowercase().orEmpty()
        if (mime.startsWith("text/") || mime.contains("json") || mime.contains("xml")) return null
        val name = MediaSniffer.fileName(p.finalUrl, p.contentDisposition, p.mime)
        val kind = MediaSniffer.kindOf(name, p.mime) ?: MediaSniffer.kindOf(p.finalUrl, p.mime)
        if (kind != MediaKind.Video && kind != MediaKind.Audio && kind != MediaKind.Stream) return null
        val ext = name.substringAfterLast('.', "").lowercase().ifBlank { MediaSniffer.extensionForMime(p.mime) ?: "mp4" }
        val stream = kind == MediaKind.Stream
        val choice = BearChoice(
            label = if (stream) "Stream" else "Original file",
            detail = listOfNotNull(ext.uppercase(), if (stream) "saved as MP4" else "direct link", if (p.resumable) "resumable" else null).joinToString(" · "),
            url = p.finalUrl, ext = if (stream) "mp4" else ext, sizeBytes = p.size,
            headers = listOfNotNull(referer?.let { "Referer" to it }, cookies?.let { "Cookie" to it }).toMap(),
            audioOnly = kind == MediaKind.Audio, protocol = if (stream) "m3u8" else "https", suggested = true,
        )
        return BearInfo(
            title = name.substringBeforeLast('.'), pageUrl = referer ?: url, extractor = "Direct link", durationSec = null, thumbnail = null,
            choices = listOf(choice), direct = true,
        )
    }

    private fun friendly(msg: String?): String {
        val m = msg.orEmpty()
        return when {
            m.contains("Remote end closed", true) || m.contains("Connection reset", true) ->
                "The site closed the connection to Bear. Links like this only open inside the page that made them: go back to that page and use Files found (the ⬇ arrow), or open Bear from that page."
            m.contains("login", true) || m.contains("sign in", true) || m.contains("cookies", true) ->
                "This video needs you signed in. Sign in to the site in this browser, keep \"Use my login\" on, and try again."
            m.contains("Unsupported URL", true) -> "Bear does not know this site. Play the video and use Files found or 🦅 Hawk."
            m.contains("HTTP Error 403", true) -> "The site refused Bear (403). Play the video and use Files found or 🦅 Hawk."
            m.isBlank() -> "Bear could not read this page"
            else -> m
        }
    }

    private fun loadThumb(url: String) = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val c = com.kaivoflow.feature.browser.download.Http.get(url, context?.userAgent, null, null, null)
            try {
                val bytes = c.inputStream.readBytes()
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { bmp -> _bear.update { it.copy(thumb = bmp.asImageBitmap()) } }
            } finally { c.disconnect() }
        }
    }

    private fun baseName(): String = _bear.value.name.trim().ifBlank { _bear.value.info?.title?.let { MediaSniffer.sanitize(it.take(120)) } ?: "video" }

    /** Sends one choice to the downloads list (the engine fetches it; video and sound are joined there). */
    fun download(choice: BearChoice) {
        val info = _bear.value.info ?: return
        val ctx = context
        val name = MediaSniffer.sanitize(baseName()) +
            (if (choice.audioOnly || choice.height == null || info.direct) "" else " ${choice.label.substringBefore(' ')}") + "." + choice.ext
        downloads.enqueue(
            NewDownload(
                url = choice.url,
                fileName = name,
                kind = if (choice.audioOnly) MediaKind.Audio else MediaKind.Video,
                mime = when { choice.audioOnly -> if (choice.ext == "webm") "audio/webm" else "audio/mp4"; choice.ext == "webm" -> "video/webm"; choice.ext == "mkv" -> "video/x-matroska"; else -> "video/mp4" },
                referer = choice.headers["Referer"] ?: info.pageUrl.ifBlank { ctx?.url },
                userAgent = choice.headers["User-Agent"] ?: ctx?.userAgent,
                // The media servers do not need the page's sign-in cookies; yt-dlp puts any they need in the headers.
                cookies = choice.headers["Cookie"],
                pageUrl = info.pageUrl.ifBlank { ctx?.url },
                isStream = choice.protocol == "m3u8",
                sizeHint = choice.sizeBytes,
                headers = choice.headers - setOf("User-Agent", "Referer", "Cookie"),
                audioUrl = choice.audioUrl,
                audioHeaders = choice.audioHeaders - setOf("Cookie"),
            ),
        )
        _bear.update { it.copy(started = it.started + choice.key) }
    }

    /** A video track and a sound track picked by hand from "All formats". */
    fun downloadPair(video: com.kaivoflow.core.browser.BearFormat, audio: com.kaivoflow.core.browser.BearFormat?) {
        val info = _bear.value.info ?: return
        val choice = if (!video.hasVideo) {
            BearChoice("Audio only", video.summary, video.url, if (video.acodec?.startsWith("opus") == true) "webm" else if (video.acodec?.startsWith("mp4a") == true) "m4a" else video.ext, video.sizeBytes, video.headers, audioOnly = true, key = video.id)
        } else com.kaivoflow.core.browser.BearParser.combine(video, audio, info.durationSec?.toDouble(), plugins.isInstalled(PluginId.FFmpeg))
        download(choice)
    }

    fun downloadSubtitle(sub: com.kaivoflow.core.browser.BearSub) {
        val info = _bear.value.info ?: return
        downloads.enqueue(NewDownload(url = sub.url, fileName = "${MediaSniffer.sanitize(baseName())}.${sub.lang}.${sub.ext}", kind = MediaKind.Other, mime = "text/plain", referer = info.pageUrl, userAgent = context?.userAgent, cookies = null, pageUrl = info.pageUrl))
        _bear.update { it.copy(started = it.started + "sub:${sub.lang}") }
    }

    fun saveThumbnail() {
        val info = _bear.value.info ?: return
        val url = info.thumbnail ?: return
        val ext = MediaSniffer.extensionOf(url)?.takeIf { it in setOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
        downloads.enqueue(NewDownload(url = url, fileName = "${MediaSniffer.sanitize(baseName())}.$ext", kind = MediaKind.Image, mime = "image/$ext", referer = info.pageUrl, userAgent = context?.userAgent, cookies = null, pageUrl = info.pageUrl))
        _bear.update { it.copy(started = it.started + "thumb") }
    }

    private fun host(url: String) = runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull()
}
