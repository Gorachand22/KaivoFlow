package com.kaivoflow.feature.browser.data

import android.content.Context
import com.kaivoflow.core.browser.AdBlocker
import com.kaivoflow.core.browser.BrowserLibrary
import com.kaivoflow.core.browser.BrowserSettings
import com.kaivoflow.core.browser.TabsState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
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

/** Bookmarks, history, shortcuts and the saved tab strip. */
@Singleton
class BrowserLibraryStore @Inject constructor(@ApplicationContext context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val libraryStore = JsonFileStore(File(context.filesDir, "browser/library.json"), BrowserLibrary.serializer(), BrowserLibrary(), scope, debounceMs = 1_000)
    private val tabsStore = JsonFileStore(File(context.filesDir, "browser/tabs.json"), TabsState.serializer(), TabsState(), scope, debounceMs = 800)

    val library: StateFlow<BrowserLibrary> = libraryStore.value
    val savedTabs: StateFlow<TabsState> = tabsStore.value

    fun updateLibrary(change: (BrowserLibrary) -> BrowserLibrary) = libraryStore.update(change)
    fun saveTabs(state: TabsState) = tabsStore.set(state.forPersistence())
}