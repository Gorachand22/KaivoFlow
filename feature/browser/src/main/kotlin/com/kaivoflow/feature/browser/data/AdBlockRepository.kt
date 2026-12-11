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

    private val _status = MutableStateFlow(readStatus())
    val status: StateFlow<Map<String, FilterListStatus>> = _status.asStateFlow()

    private val _building = MutableStateFlow(false)
    val building: StateFlow<Boolean> = _building.asStateFlow()

    init {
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
        }
    }

    /** Downloads [lists] (all enabled ones when null) and rebuilds the blocker. */
    fun update(lists: List<FilterListConfig>? = null) {
        scope.launch { updateLists(lists ?: settingsStore.settings.value.filterLists.filter { it.enabled }) }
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

    private fun download(list: FilterListConfig): Long {
        val conn = URL(list.url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) KaivoBrowser")
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            val tmp = File(dir, "${list.id}.tmp")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (tmp.length() < 64) { tmp.delete(); error("Empty list") }
            val target = File(dir, "${list.id}.txt")
            target.delete()
            tmp.renameTo(target)
            return target.length()
        } finally {
            conn.disconnect()
        }
    }

    private fun rebuild() {
        rebuildJob?.cancel()
        rebuildJob = scope.launch {
            buildLock.withLock {
                _building.value = true
                val s: BrowserSettings = settingsStore.settings.value
                val texts = buildList {
                    add(AdBlocker.DEFAULT_RULES)
                    s.filterLists.filter { it.enabled }.forEach { list ->
                        File(dir, "${list.id}.txt").takeIf { it.exists() }?.let { f -> runCatching { add(f.readText()) } }
                    }
                    if (s.customBlockRules.isNotBlank()) add(s.customBlockRules)
                }
                val built = runCatching { AdBlocker.build(texts) }.getOrNull()
                if (built != null) {
                    current = built
                    _ruleCount.value = built.ruleCount
                    _cosmeticCount.value = built.cosmeticCount
                }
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
    }
}
