package com.kaivoflow.feature.rpa.data

import android.content.Context
import com.kaivoflow.core.rpa.model.RpaFlow
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * RPA flows on disk: one JSON file each in files/rpa/flows (its own folder; the Flow database is not touched).
 * Writes are debounced and atomic (temp file + rename), so typing in a parameter does not hammer the disk; pictures no
 * flow uses any more are cleaned up when the studio starts.
 */
@Singleton
class RpaFlowStore @Inject constructor(@ApplicationContext context: Context) {
    private val root = context.filesDir
    private val dir = File(root, "rpa/flows").apply { mkdirs() }
    /** On disk without indentation: smaller files, faster saves (reading accepts both). */
    private val compact = kotlinx.serialization.json.Json(RpaFlow.json) { prettyPrint = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = HashMap<String, Job>()

    private val _flows = MutableStateFlow<List<RpaFlow>>(emptyList())
    val flows: StateFlow<List<RpaFlow>> = _flows.asStateFlow()

    /** Recently deleted flows (30 days), newest first. */
    private val trash = File(root, "rpa/trash")
    private val _deleted = MutableStateFlow<List<Deleted>>(emptyList())
    val deleted: StateFlow<List<Deleted>> = _deleted.asStateFlow()

    init {
        scope.launch {
            val loaded = dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f -> runCatching { RpaFlow.decode(f.readText()) }.getOrNull() }
            _flows.value = loaded.sortedByDescending { it.updatedAt }
            _deleted.value = loadTrash()
            cleanPictures(loaded + _deleted.value.map { it.flow })
        }
    }

    /**
     * Pictures no flow uses any more (steps recorded and thrown away, elements or flows deleted) are removed, once a
     * day old so a recording in progress keeps its own.
     */
    private fun cleanPictures(flows: List<RpaFlow>) {
        val used = flows.flatMap { f -> f.uiElements.map { it.image } + f.images.map { it.file } }.filter { it.isNotBlank() }.map { File(it).canonicalPath }.toSet()
        val dayAgo = System.currentTimeMillis() - 24 * 3600_000L
        listOf(File(root, "rpa/snapshots"), File(root, "rpa/images")).forEach { folder ->
            folder.walkBottomUp().forEach { f ->
                when {
                    f.isFile && f.lastModified() < dayAgo && f.canonicalPath !in used -> f.delete()
                    f.isDirectory && f != folder && f.list().isNullOrEmpty() -> f.delete()
                }
            }
        }
    }

    fun get(id: String): RpaFlow? = _flows.value.firstOrNull { it.id == id }

    fun create(name: String = nextName(), runDelayMs: Int = 100): RpaFlow {
        val now = System.currentTimeMillis()
        val flow = RpaFlow(id = UUID.randomUUID().toString(), name = name, createdAt = now, updatedAt = now, runDelayMs = runDelayMs)
        save(flow, immediate = true)
        return flow
    }

    fun duplicate(id: String): RpaFlow? {
        val src = get(id) ?: return null
        val now = System.currentTimeMillis()
        val copy = src.copy(id = UUID.randomUUID().toString(), name = src.name + " (copy)", createdAt = now, updatedAt = now)
        save(copy, immediate = true)
        return copy
    }

    fun save(flow: RpaFlow, immediate: Boolean = false) {
        val f = flow.copy(updatedAt = System.currentTimeMillis())
        _flows.update { list -> (listOf(f) + list.filterNot { it.id == f.id }).sortedByDescending { it.updatedAt } }
        pending.remove(f.id)?.cancel()
        pending[f.id] = scope.launch {
            if (!immediate) delay(400)
            val tmp = File(dir, "${f.id}.json.tmp")
            tmp.writeText(compact.encodeToString(RpaFlow.serializer(), f))
            tmp.renameTo(File(dir, "${f.id}.json"))
        }
    }

    /** Deleting moves the flow to Recently deleted, where it stays 30 days and can be restored. */
    fun delete(id: String) {
        pending.remove(id)?.cancel()
        val flow = get(id)
        _flows.update { list -> list.filterNot { it.id == id } }
        if (flow != null) _deleted.update { list -> listOf(Deleted(flow, System.currentTimeMillis())) + list }
        scope.launch {
            val f = File(dir, "$id.json")
            trash.mkdirs()
            if (f.exists() && !f.renameTo(File(trash, "$id.json"))) f.delete()
            File(trash, "$id.json").setLastModified(System.currentTimeMillis())
        }
    }

    /** A flow in Recently deleted and when it was deleted. */
    data class Deleted(val flow: RpaFlow, val at: Long)

    /** Brings a deleted flow back. */
    fun restore(id: String) {
        val d = _deleted.value.firstOrNull { it.flow.id == id } ?: return
        _deleted.update { list -> list.filterNot { it.flow.id == id } }
        scope.launch { File(trash, "$id.json").delete() }
        save(d.flow, immediate = true)
    }

    /** Removes a deleted flow for good. */
    fun purge(id: String) {
        _deleted.update { list -> list.filterNot { it.flow.id == id } }
        scope.launch { File(trash, "$id.json").delete() }
    }

    /** Recently deleted flows, dropping those older than 30 days. */
    private fun loadTrash(): List<Deleted> {
        val monthAgo = System.currentTimeMillis() - 30L * 24 * 3600_000
        return trash.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            if (f.lastModified() < monthAgo) { f.delete(); null }
            else runCatching { Deleted(RpaFlow.decode(f.readText()), f.lastModified()) }.getOrNull()
        }.sortedByDescending { it.at }
    }

    private fun nextName(): String {
        val taken = _flows.value.map { it.name }.toSet()
        var i = 1
        while ("RPA flow $i" in taken) i++
        return "RPA flow $i"
    }
}
