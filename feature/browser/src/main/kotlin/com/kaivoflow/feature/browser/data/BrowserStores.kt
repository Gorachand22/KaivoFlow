package com.kaivoflow.feature.browser.data

import android.content.Context
import com.kaivoflow.core.browser.AdBlocker
import com.kaivoflow.core.browser.BrowserLibrary
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.HistoryEntry
import com.kaivoflow.core.browser.TabsState
import com.kaivoflow.core.browser.UrlResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** JSON used for every browser file: tolerant of fields added or removed between versions. */
internal val BrowserJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; coerceInputValues = true }

/**
 * A value kept in one private JSON file under `files/browser/`. Reads once at start, writes in the background
 * (debounced) after changes. A corrupt file falls back to the default rather than crashing the browser.
 */
internal class JsonFileStore<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    default: T,
    scope: CoroutineScope,
    debounceMs: Long = 400,
) {
    private val state = MutableStateFlow(read() ?: default)
    val value: StateFlow<T> = state.asStateFlow()

    init {
        @OptIn(FlowPreview::class)
        state.drop(1).debounce(debounceMs).onEach(::write).launchIn(scope)
    }

    fun update(change: (T) -> T) = state.update(change)
    fun set(value: T) { state.value = value }

    private fun read(): T? = runCatching {
        if (file.exists()) BrowserJson.decodeFromString(serializer, file.readText()) else null
    }.getOrNull()

    private fun write(value: T) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(BrowserJson.encodeToString(serializer, value))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
}

/** Browser settings, shared by the browser and the Browser tab in Settings. */
@Singleton
class BrowserSettingsStore @Inject constructor(@ApplicationContext context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = JsonFileStore(File(context.filesDir, "browser/settings.json"), BrowserSettings.serializer(), BrowserSettings(), scope, debounceMs = 150)

    val settings: StateFlow<BrowserSettings> = store.value
    fun update(change: (BrowserSettings) -> BrowserSettings) = store.update(change)
    fun reset() = store.set(BrowserSettings())
}

/**
 * Bookmarks, history, shortcuts and the saved tab strip.
 *
 * Bookmarks and shortcuts are a small JSON file. History lives in its own database ([HistoryDatabase]): a visit is
 * one small insert instead of rewriting a file of thousands of visits, and only the newest visits are kept in
 * memory ([library]'s `history`); the History sheet and the dashboard ask the database for the rest.
 */
@Singleton
class BrowserLibraryStore @Inject constructor(@ApplicationContext context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val libraryStore = JsonFileStore(File(context.filesDir, "browser/library.json"), BrowserLibrary.serializer(), BrowserLibrary(), scope, debounceMs = 1_000)
    private val tabsStore = JsonFileStore(File(context.filesDir, "browser/tabs.json"), TabsState.serializer(), TabsState(), scope, debounceMs = 800)
    private val db = HistoryDatabase.open(context)
    private val dao = db.history()
    /** History writes run one at a time, in order. */
    private val writes = kotlinx.coroutines.sync.Mutex()
    private var inserts = 0

    private val recent: StateFlow<List<HistoryEntry>?> = dao.recent(RECENT)
        .map { rows -> rows.map { HistoryEntry(it.url, it.title, it.visitedAt) } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** The library with the newest visits as its history (until the database answers: what the old file had). */
    val library: StateFlow<BrowserLibrary> = combine(libraryStore.value, recent) { lib, rec -> if (rec == null) lib else lib.copy(history = rec) }
        .stateIn(scope, SharingStarted.Eagerly, libraryStore.value.value)
    val savedTabs: StateFlow<TabsState> = tabsStore.value

    init {
        // History used to be inside library.json: move it into the database once.
        val legacy = libraryStore.value.value.history
        if (legacy.isNotEmpty()) scope.launch {
            writes.withLock {
                if (dao.count() == 0) dao.insertAll(legacy.asReversed().map(::row))
                libraryStore.update { it.copy(history = emptyList()) }
            }
        }
    }

    /** Changes bookmarks and shortcuts. History is changed only through the history functions below. */
    fun updateLibrary(change: (BrowserLibrary) -> BrowserLibrary) =
        libraryStore.update { stored -> change(stored.copy(history = library.value.history)).copy(history = stored.history) }

    fun saveTabs(state: TabsState) = tabsStore.set(state.forPersistence())

    // region History

    /** Records a visit. A reload of the page just visited updates it instead of adding a duplicate; internal pages are never recorded. */
    fun visit(url: String, title: String, now: Long) {
        if (UrlResolver.isInternal(url) || !(url.startsWith("http://") || url.startsWith("https://"))) return
        scope.launch {
            writes.withLock {
                val head = dao.latest()
                if (head != null && head.url == url) dao.touch(head.id, title.ifBlank { head.title }, now)
                else {
                    dao.insert(row(HistoryEntry(url, title, now)))
                    if (++inserts % 200 == 0) dao.trim(MAX_HISTORY)
                }
            }
        }
    }

    /** A page's title arrived after its visit was recorded. */
    fun retitle(url: String, title: String) {
        if (title.isBlank()) return
        scope.launch { writes.withLock { dao.latest()?.takeIf { it.url == url }?.let { dao.retitle(it.id, title) } } }
    }

    fun removeHistory(url: String) { scope.launch { writes.withLock { dao.deleteUrl(url) } } }
    fun clearHistory() { scope.launch { writes.withLock { dao.clear() } } }

    /** History matching [query] (title or address), newest first, at most [limit] visits. */
    fun searchHistory(query: String, limit: Int): Flow<List<HistoryEntry>> =
        dao.search(query.trim(), limit).map { rows -> rows.map { HistoryEntry(it.url, it.title, it.visitedAt) } }

    fun visitTimesSince(since: Long): Flow<List<Long>> = dao.visitTimesSince(since)
    fun topSitesSince(since: Long, limit: Int): Flow<List<Pair<String, Int>>> = dao.topHostsSince(since, limit).map { l -> l.map { it.host to it.n } }

    /** Everything, history included: for the backup file. */
    suspend fun fullLibrary(): BrowserLibrary = libraryStore.value.value.copy(history = dao.all().map { HistoryEntry(it.url, it.title, it.visitedAt) })

    /** Replaces everything with a backup's contents. */
    fun restore(from: BrowserLibrary) {
        libraryStore.set(from.copy(history = emptyList()))
        scope.launch { writes.withLock { dao.replaceAll(from.history.take(MAX_HISTORY).asReversed().map(::row)) } }
    }

    // region Read later

    private val readDao = db.readLater()
    /** The reading list: unread first, newest first. */
    val readLater: StateFlow<List<ReadLaterRow>> = readDao.all().stateIn(scope, SharingStarted.Eagerly, emptyList())

    suspend fun addReadLater(url: String, title: String, now: Long) {
        val old = readDao.get(url)
        readDao.put(ReadLaterRow(url, title.ifBlank { old?.title ?: url }, UrlResolver.hostOf(url)?.removePrefix("www.").orEmpty(), now, read = false, archive = old?.archive))
    }
    suspend fun setReadLaterArchive(url: String, path: String?) = readDao.setArchive(url, path)
    fun setRead(url: String, read: Boolean) { scope.launch { readDao.setRead(url, read) } }
    /** Removes a page from the list and deletes its offline copy. */
    fun removeReadLater(url: String) {
        scope.launch {
            readDao.get(url)?.archive?.let { File(it).delete() }
            readDao.delete(url)
        }
    }

    // endregion

    private fun row(e: HistoryEntry) = HistoryRow(url = e.url, title = e.title, visitedAt = e.visitedAt, host = UrlResolver.hostOf(e.url)?.removePrefix("www.").orEmpty())

    // endregion

    companion object {
        /** Visits kept in memory for the home page, the address bar and the week view. */
        const val RECENT = 400
        /** Visits kept in the database. */
        const val MAX_HISTORY = 20_000
    }
}