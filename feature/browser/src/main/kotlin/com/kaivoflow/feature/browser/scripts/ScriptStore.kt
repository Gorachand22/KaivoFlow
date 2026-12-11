package com.kaivoflow.feature.browser.scripts

import android.content.Context
import com.kaivoflow.core.browser.ExtensionManifest
import com.kaivoflow.core.browser.ScriptHeader
import com.kaivoflow.core.browser.SiteScript
import com.kaivoflow.feature.browser.data.BrowserJson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.ListSerializer
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Site scripts on disk: `files/browser/scripts/<folder>/…` holds each script's (or extension's) files, and
 * `index.json` lists them. Scripts stay editable text files, separate from the app, so a site's layout change is
 * fixed by editing a script, not by updating KaivoFlow.
 */
@Singleton
class ScriptStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val root = File(context.filesDir, "browser/scripts").apply { mkdirs() }
    private val index = File(root, "index.json")
    private val serializer = ListSerializer(SiteScript.serializer())
    private val textCache = ConcurrentHashMap<String, String>()

    private val _scripts = MutableStateFlow(load())
    val scripts: StateFlow<List<SiteScript>> = _scripts.asStateFlow()

    fun dirOf(s: SiteScript) = File(root, s.dir)

    /** A file of [s] as text (cached), or null. Paths cannot leave the script's folder. */
    fun read(s: SiteScript, path: String): String? {
        val f = safeFile(s, path) ?: return null
        val key = f.absolutePath + ":" + f.lastModified()
        return textCache[key] ?: runCatching { f.readText() }.getOrNull()?.also { textCache[key] = it }
    }

    fun readBytes(s: SiteScript, path: String): ByteArray? = safeFile(s, path)?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }

    private fun safeFile(s: SiteScript, path: String): File? {
        val clean = com.kaivoflow.core.browser.ZipPaths.safe(path.substringBefore('?').substringBefore('#')) ?: return null
        val dir = dirOf(s)
        val f = File(dir, clean)
        return f.takeIf { it.canonicalPath.startsWith(dir.canonicalPath) }
    }

    fun write(s: SiteScript, path: String, text: String) {
        val f = safeFile(s, path) ?: return
        f.parentFile?.mkdirs()
        f.writeText(text)
        change { list -> list.map { if (it.id == s.id) it.copy(updatedAt = System.currentTimeMillis()) else it } }
    }

    fun update(s: SiteScript) = change { list -> list.map { if (it.id == s.id) s.copy(updatedAt = System.currentTimeMillis()) else it } }
    fun setEnabled(id: String, on: Boolean) = change { list -> list.map { if (it.id == id) it.copy(enabled = on) else it } }

    fun delete(id: String) {
        val s = _scripts.value.firstOrNull { it.id == id } ?: return
        change { list -> list.filterNot { it.id == id } }
        // A shared extension folder goes only when its last script does.
        if (_scripts.value.none { it.dir == s.dir }) dirOf(s).deleteRecursively()
        File(root, ".storage/${s.id}.json").delete()
    }

    /** A new script from pasted or picked code (a user-script header sets its name and pages). */
    fun addCode(code: String, fallbackName: String = "My script", source: String = "new"): SiteScript {
        val id = UUID.randomUUID().toString().take(12)
        val s = ScriptHeader.read(code, id, fallbackName).copy(source = source, installedAt = now(), updatedAt = now())
        File(dirOf(s), "script.js").apply { parentFile?.mkdirs(); writeText(code) }
        change { it + s }
        return s
    }

    /**
     * Installs a Chrome extension from its files (a .zip, or a bundled pack): one site script per content-script
     * entry, all sharing the extension's folder. Returns the scripts created.
     */
    fun installExtension(files: Map<String, ByteArray>, source: String, enabled: Boolean = true): List<SiteScript> {
        // The manifest may sit inside one top folder of the zip.
        val manifestPath = files.keys.filter { it.endsWith("manifest.json") }.minByOrNull { it.count { c -> c == '/' } } ?: error("No manifest.json in this file")
        val prefix = manifestPath.removeSuffix("manifest.json")
        val info = ExtensionManifest.parse(files.getValue(manifestPath).decodeToString()) ?: error("This extension has no content scripts to run")
        val folder = "ext-" + info.name.lowercase().filter { it.isLetterOrDigit() }.take(20).ifBlank { "pack" }
        // Reinstalling the same extension replaces it.
        _scripts.value.filter { it.folder == folder }.forEach { s -> change { l -> l.filterNot { it.id == s.id } } }
        val dir = File(root, folder).apply { deleteRecursively(); mkdirs() }
        files.forEach { (path, bytes) ->
            if (!path.startsWith(prefix)) return@forEach
            val rel = com.kaivoflow.core.browser.ZipPaths.safe(path.removePrefix(prefix)) ?: return@forEach
            File(dir, rel).apply { parentFile?.mkdirs(); writeBytes(bytes) }
        }
        val created = info.entries.map { e ->
            SiteScript(
                id = UUID.randomUUID().toString().take(12),
                name = "${ExtensionManifest.label(e).substringBefore('.').replaceFirstChar { it.uppercase() }} downloader".takeIf { source.startsWith("pack:") } ?: "${info.name} · ${ExtensionManifest.label(e)}",
                matches = e.matches, excludes = e.excludes, js = e.js, css = e.css,
                enabled = enabled, version = info.version, description = info.description, author = info.author,
                source = source, installedAt = now(), updatedAt = now(), pack = info.name, folder = folder,
                downloadFolder = "",
            )
        }
        change { it + created }
        return created
    }

    fun installZip(bytes: ByteArray, source: String = "zip"): List<SiteScript> {
        val files = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory) files[e.name.replace('\\', '/')] = zip.readBytes()
            }
        }
        return installExtension(files, source)
    }

    /** Installs a pack shipped inside the app (assets/site_scripts/<name>/). */
    fun installAssetPack(name: String, enabled: Boolean = true): List<SiteScript> {
        val base = "site_scripts/$name"
        val files = LinkedHashMap<String, ByteArray>()
        fun walk(path: String) {
            val children = context.assets.list(path).orEmpty()
            if (children.isEmpty()) runCatching { context.assets.open(path).use { files[path.removePrefix("$base/")] = it.readBytes() } }
            else children.forEach { walk("$path/$it") }
        }
        walk(base)
        return installExtension(files, "pack:$name", enabled)
    }

    fun hasPack(name: String) = _scripts.value.any { it.source == "pack:$name" }

    // Per-script storage (chrome.storage / Kaivo.storage)

    fun storage(id: String): String = runCatching { File(root, ".storage/$id.json").takeIf { it.exists() }?.readText() }.getOrNull() ?: "{}"

    fun saveStorage(id: String, json: String) {
        if (json.length > 2_000_000) return
        File(root, ".storage").mkdirs()
        File(root, ".storage/$id.json").writeText(json)
    }

    private fun now() = System.currentTimeMillis()

    private fun change(transform: (List<SiteScript>) -> List<SiteScript>) {
        _scripts.update(transform)
        runCatching {
            val tmp = File(root, "index.json.tmp")
            tmp.writeText(BrowserJson.encodeToString(serializer, _scripts.value))
            if (!tmp.renameTo(index)) { index.delete(); tmp.renameTo(index) }
        }
    }

    private fun load(): List<SiteScript> = runCatching { if (index.exists()) BrowserJson.decodeFromString(serializer, index.readText()) else emptyList() }.getOrDefault(emptyList())
}
