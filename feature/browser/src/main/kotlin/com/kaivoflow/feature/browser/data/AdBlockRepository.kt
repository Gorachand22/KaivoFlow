package com.kaivoflow.feature.browser.data

import android.content.Context
import com.kaivoflow.core.browser.AdBlocker
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.FilterListConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/** What the settings screen shows for one filter list. */
@Serializable
data class FilterListStatus(
    val updatedAt: Long = 0,
    val sizeBytes: Long = 0,
    val error: String? = null,
    val updating: Boolean = false,
)

/**
 * Keeps filter lists on disk and the compiled blocker in memory.
 *
 * Lists download in the background on first run and refresh every few days when auto-update is on. The
 * blocker is rebuilt off the main thread whenever lists, the person's own rules or the enabled set change,
 * and the WebView network thread reads [current] lock-free.
 */
@Singleton
class AdBlockRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsStore: BrowserSettingsStore,
    /** Scriptlet code and redirect stand-ins the lists refer to. */
    val resources: ShieldResources,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = File(context.filesDir, "browser/filters").apply { mkdirs() }
    private val statusFile = File(dir, "status.json")
    private val buildLock = Mutex()
    private var rebuildJob: Job? = null

    @Volatile var current: AdBlocker = AdBlocker.parse(AdBlocker.DEFAULT_RULES)
        private set

    private val _ruleCount = MutableStateFlow(current.ruleCount)
    val ruleCount: StateFlow<Int> = _ruleCount.asStateFlow()

    private val _cosmeticCount = MutableStateFlow(current.cosmeticCount)
    val cosmeticCount: StateFlow<Int> = _cosmeticCount.asStateFlow()

    private val _scriptletCount = MutableStateFlow(0)
    /** Site scripts (`##+js`) the lists define, e.g. the ones that strip ads from YouTube's player data. */
    val scriptletCount: StateFlow<Int> = _scriptletCount.asStateFlow()

    /** Bumped each time a new blocker is in place, so page scripts built from the old one are rebuilt. */
    @Volatile var generation: Int = 0
        private set

    private val _status = MutableStateFlow(readStatus())
    val status: StateFlow<Map<String, FilterListStatus>> = _status.asStateFlow()

    private val _building = MutableStateFlow(false)
    val building: StateFlow<Boolean> = _building.asStateFlow()

    init {
        // Older installs had separate EasyList / uBlock lists: fold them into Brave's combined default lists.
        settingsStore.update { s -> FilterListConfig.migrate(s.filterLists).let { m -> if (m == s.filterLists) s else s.copy(filterLists = m) } }
        scope.launch(Dispatchers.IO) { resources.load() }
        @OptIn(FlowPreview::class)
        settingsStore.settings
            .map { Triple(it.filterLists.filter { l -> l.enabled }.map { l -> l.id }, it.customBlockRules, it.blockAds) }
            .distinctUntilChanged()
            .debounce(400)
            .onEach { rebuild() }
            .launchIn(scope)
        scope.launch {
            delay(3_000) // let the app settle first
            val s = settingsStore.settings.value
            val stale = s.filterLists.filter { it.enabled }.filter { list ->
                val st = _status.value[list.id]
                !File(dir, "${list.id}.txt").exists() || (s.autoUpdateFilterLists && System.currentTimeMillis() - (st?.updatedAt ?: 0) > UPDATE_EVERY_MS)
            }
            if (stale.isNotEmpty()) updateLists(stale)
            if (s.blockAds && resources.stale(if (s.autoUpdateFilterLists) UPDATE_EVERY_MS else Long.MAX_VALUE / 2)) {
                withContext(Dispatchers.IO) { runCatching { resources.update() } }
            }
        }
    }

    /** Downloads [lists] (all enabled ones when null) and rebuilds the blocker. */
    fun update(lists: List<FilterListConfig>? = null) {
        scope.launch {
            updateLists(lists ?: settingsStore.settings.value.filterLists.filter { it.enabled })
            // "Update now" for all lists refreshes the scriptlet code too.
            if (lists == null) withContext(Dispatchers.IO) { runCatching { resources.update() } }
        }
    }

    fun addCustomList(name: String, url: String) {
        val id = "custom-" + url.hashCode().toUInt().toString(16)
        settingsStore.update { s ->
            if (s.filterLists.any { it.url == url }) s
            else s.copy(filterLists = s.filterLists + FilterListConfig(id, name.ifBlank { url.substringAfterLast('/') }, url, enabled = true, builtIn = false))
        }
        update(listOf(FilterListConfig(id, name, url)))
    }

    fun removeList(id: String) {
        settingsStore.update { s -> s.copy(filterLists = s.filterLists.filterNot { it.id == id && !it.builtIn }) }
        File(dir, "$id.txt").delete()
    }

    fun setEnabled(id: String, enabled: Boolean) {
        settingsStore.update { s -> s.copy(filterLists = s.filterLists.map { if (it.id == id) it.copy(enabled = enabled) else it }) }
        if (enabled && !File(dir, "$id.txt").exists()) settingsStore.settings.value.filterLists.firstOrNull { it.id == id }?.let { update(listOf(it)) }
    }

    /** Adds a cosmetic rule for one site (used by "Hide element"). */
    fun hideOnSite(host: String, selector: String) {
        val rule = "$host##$selector"
        settingsStore.update { s -> if (s.customBlockRules.lines().any { it.trim() == rule }) s else s.copy(customBlockRules = (s.customBlockRules.trimEnd() + "\n" + rule).trim()) }
    }

    private suspend fun updateLists(lists: List<FilterListConfig>) {
        lists.forEach { list -> setStatus(list.id) { it.copy(updating = true, error = null) } }
        lists.forEach { list ->
            val result = withContext(Dispatchers.IO) { runCatching { download(list) } }
            setStatus(list.id) { st ->
                result.fold(
                    onSuccess = { bytes -> FilterListStatus(updatedAt = System.currentTimeMillis(), sizeBytes = bytes) },
                    onFailure = { e -> st.copy(updating = false, error = e.message ?: "Download failed") },
                )
            }
        }
        rebuild()
    }

    /**
     * Downloads every file of [list] and joins them into one cached list (a failed file fails the whole list).
     * Each file is kept separately with its ETag / Last-Modified, so an update only fetches files that changed
     * (the server answers 304 for the rest).
     */
    private fun download(list: FilterListConfig): Long {
        val partsDir = File(dir, "parts").apply { mkdirs() }
        val meta = readMeta()
        val parts = list.urls.map { url ->
            val part = File(partsDir, partName(url))
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) KaivoBrowser")
                if (part.exists() && part.length() > 0) meta[url]?.let { (etag, modified) ->
                    if (etag.isNotEmpty()) conn.setRequestProperty("If-None-Match", etag)
                    if (modified.isNotEmpty()) conn.setRequestProperty("If-Modified-Since", modified)
                }
                val code = conn.responseCode
                when {
                    code == HttpURLConnection.HTTP_NOT_MODIFIED && part.exists() -> Unit
                    code in 200..299 -> {
                        val tmp = File(part.path + ".tmp")
                        conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                        if (tmp.length() < 16) { tmp.delete(); error("Empty file (${url.substringAfterLast('/')})") }
                        part.delete(); tmp.renameTo(part)
                        meta[url] = (conn.getHeaderField("ETag").orEmpty()) to (conn.getHeaderField("Last-Modified").orEmpty())
                    }
                    else -> error("HTTP $code (${url.substringAfterLast('/')})")
                }
            } finally {
                conn.disconnect()
            }
            part
        }
        writeMeta(meta)
        val tmp = File(dir, "${list.id}.tmp")
        tmp.outputStream().buffered().use { out -> parts.forEach { p -> p.inputStream().use { it.copyTo(out) }; out.write('\n'.code) } }
        if (tmp.length() < 64) { tmp.delete(); error("Empty list") }
        val target = File(dir, "${list.id}.txt")
        target.delete()
        tmp.renameTo(target)
        return target.length()
    }

    private fun partName(url: String): String =
        java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }.take(20) + ".txt"

    private val metaFile get() = File(dir, "parts/meta.tsv")

    @Synchronized private fun readMeta(): MutableMap<String, Pair<String, String>> = runCatching {
        metaFile.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 3 }?.let { it[0] to (it[1] to it[2]) } }.toMap(HashMap())
    }.getOrDefault(HashMap())

    @Synchronized private fun writeMeta(meta: Map<String, Pair<String, String>>) {
        // Merge with what other lists wrote meanwhile.
        val all = readMeta().apply { putAll(meta) }
        runCatching { metaFile.writeText(all.entries.joinToString("\n") { "${it.key}\t${it.value.first}\t${it.value.second}" }) }
    }

    private val _buildMs = MutableStateFlow(0L)
    /** How long the last filter build took (shown in Settings, logged as KaivoShields). */
    val buildMs: StateFlow<Long> = _buildMs.asStateFlow()

    private fun rebuild() {
        rebuildJob?.cancel()
        rebuildJob = scope.launch {
            buildLock.withLock {
                _building.value = true
                val s: BrowserSettings = settingsStore.settings.value
                val texts = buildList {
                    add(AdBlocker.Source(AdBlocker.DEFAULT_RULES))
                    s.filterLists.filter { it.enabled }.forEach { list ->
                        File(dir, "${list.id}.txt").takeIf { it.exists() }?.let { f ->
                            runCatching { add(AdBlocker.Source(f.readText(), trusted = list.trusted && list.builtIn, firstParty = list.id == FIRST_PARTY_LIST)) }
                        }
                    }
                    if (s.customBlockRules.isNotBlank()) add(AdBlocker.Source(s.customBlockRules))
                }
                val started = android.os.SystemClock.elapsedRealtime()
                val built = runCatching { AdBlocker.buildSources(texts) }.getOrNull()
                _buildMs.value = android.os.SystemClock.elapsedRealtime() - started
                android.util.Log.i("KaivoShields", "Filters built in ${_buildMs.value} ms: ${built?.ruleCount} network, ${built?.cosmeticCount} cosmetic, ${built?.scriptletCount} scriptlets from ${texts.size} sources")
                if (built != null) {
                    current = built
                    generation++
                    _ruleCount.value = built.ruleCount
                    _cosmeticCount.value = built.cosmeticCount
                    _scriptletCount.value = built.scriptletCount
                }
                // Files of lists that no longer exist (older builds' separate EasyList / uBlock copies) are removed.
                val ids = s.filterLists.map { it.id }.toSet()
                dir.listFiles { f -> f.name.endsWith(".txt") && !f.name.startsWith("brave-https") && f.name.removeSuffix(".txt") !in ids }?.forEach { it.delete() }
                val usedParts = s.filterLists.flatMap { it.urls }.map(::partName).toSet()
                File(dir, "parts").listFiles { f -> f.name.endsWith(".txt") && f.name !in usedParts }?.forEach { it.delete() }
                _building.value = false
            }
        }
    }

    private fun setStatus(id: String, change: (FilterListStatus) -> FilterListStatus) {
        _status.update { it + (id to change(it[id] ?: FilterListStatus())) }
        runCatching { statusFile.writeText(BrowserJson.encodeToString(statusSerializer, _status.value.mapValues { it.value.copy(updating = false) })) }
    }

    private fun readStatus(): Map<String, FilterListStatus> = runCatching {
        if (statusFile.exists()) BrowserJson.decodeFromString(statusSerializer, statusFile.readText()) else emptyMap()
    }.getOrDefault(emptyMap())

    private val statusSerializer get() = MapSerializer(String.serializer(), FilterListStatus.serializer())

    companion object {
        const val UPDATE_EVERY_MS = 4L * 24 * 60 * 60 * 1000
        private const val FIRST_PARTY_LIST = "brave-firstparty"
    }
}
