package com.kaivoflow.feature.browser.scripts

import android.content.Context
import com.kaivoflow.core.browser.ExtensionManifest
import com.kaivoflow.core.browser.ScriptHeader
import com.kaivoflow.core.browser.ScriptRules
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
 * Site scripts on disk: `files/browser/scripts/<folder>/…` holds each script's (or script pack's) files, and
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
        // A shared pack folder goes only when its last script does.
        if (_scripts.value.none { it.dir == s.dir }) dirOf(s).deleteRecursively()
        File(root, ".storage/${s.id}.json").delete()
    }

    /** What an install added, and notes about parts that can't run on a phone. */
    data class Installed(val scripts: List<SiteScript>, val notes: List<String> = emptyList())

    /**
     * Adds a script someone picked or downloaded, after [ScriptRules.checkScript]: a file without a proper header is
     * refused with the reasons ([ScriptRules.Rejected]) instead of being installed half-working.
     */
    fun importScript(code: String, fileName: String, source: String): Installed {
        val report = ScriptRules.checkScript(code, fileName)
        if (!report.ok) throw ScriptRules.Rejected(report)
        val name = fileName.substringAfterLast('/').removeSuffix(".js").removeSuffix(".user").ifBlank { "Script" }
        return Installed(listOf(addCode(code, name, source)), report.notes)
    }

    /** A new script from code (a user-script header sets its name and pages). */
    fun addCode(code: String, fallbackName: String = "My script", source: String = "new"): SiteScript {
        val id = UUID.randomUUID().toString().take(12)
        val s = ScriptHeader.read(code, id, fallbackName).copy(source = source, installedAt = now(), updatedAt = now())
        File(dirOf(s), "script.js").apply { parentFile?.mkdirs(); writeText(code) }
        change { it + s }
        return s
    }

    /**
     * Installs what a folder or .zip holds: a script pack when it has manifest.json, otherwise every `.js` file in it
     * as its own script ([ScriptRules.checkScriptFolder]). Nothing is installed when any file has a problem.
     */
    fun installFiles(files: Map<String, ByteArray>, source: String): Installed {
        if (ScriptRules.manifestPath(files.keys) != null) return installPack(files, source)
        val report = ScriptRules.checkScriptFolder(files)
        if (!report.ok) throw ScriptRules.Rejected(report)
        val added = ScriptRules.scriptFiles(files.keys).map { path ->
            val code = files.getValue(path).decodeToString()
            val fallback = path.substringAfterLast('/').removeSuffix(".js").removeSuffix(".user")
            val parsed = ScriptHeader.read(code, "", fallback)
            // Adding a script with the same name again updates it in place (keeps its on/off and saved data).
            val existing = _scripts.value.firstOrNull { it.pack.isBlank() && it.name == parsed.name }
            if (existing == null) addCode(code, fallback, source) else {
                write(existing, existing.js.firstOrNull() ?: "script.js", code)
                existing.copy(matches = parsed.matches, excludes = parsed.excludes, version = parsed.version, description = parsed.description, author = parsed.author)
                    .also { update(it) }
            }
        }
        return Installed(added, report.notes)
    }

    /**
     * Installs a script pack (a folder or .zip with manifest.json — the shape of a Chrome extension, or a bundled
     * pack): one site script per content-script entry, all sharing the pack's folder. Returns the scripts created.
     */
    fun installPack(files: Map<String, ByteArray>, source: String, enabled: Boolean = true): Installed {
        val report = ScriptRules.checkPack(files)
        if (!report.ok) throw ScriptRules.Rejected(report)
        // The manifest may sit inside one top folder of the zip.
        val manifestPath = ScriptRules.manifestPath(files.keys)!!
        val prefix = manifestPath.removeSuffix("manifest.json")
        val info = ExtensionManifest.parse(files.getValue(manifestPath).decodeToString()) ?: throw ScriptRules.Rejected(ScriptRules.Report(listOf("This pack has no content scripts to run.")))
        val folder = "ext-" + info.name.lowercase().filter { it.isLetterOrDigit() }.take(20).ifBlank { "pack" }
        // Reinstalling the same pack replaces it (each script keeps its on/off switch).
        val wasOff = _scripts.value.filter { it.folder == folder && !it.enabled }.map { it.js }.toSet()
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
                enabled = enabled && e.js !in wasOff, version = info.version, description = info.description, author = info.author,
                source = source, installedAt = now(), updatedAt = now(), pack = info.name, folder = folder,
                downloadFolder = "",
            )
        }
        change { it + created }
        return Installed(created, report.notes)
    }

    fun installZip(bytes: ByteArray, source: String = "zip"): Installed {
        val files = LinkedHashMap<String, ByteArray>()
        runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (!e.isDirectory) files[e.name.replace('\\', '/')] = zip.readBytes()
                }
            }
        }.onFailure { throw ScriptRules.Rejected(ScriptRules.Report(listOf("This .zip file can't be opened. Zip the script folder again and retry."))) }
        if (files.isEmpty()) throw ScriptRules.Rejected(ScriptRules.Report(listOf("This is not a .zip file, or it is empty.")))
        return installFiles(files, source)
    }

    /**
     * Installs the scripts in a folder picked with the system folder picker: a script pack or loose `.js` files.
     * Hidden files and folders (.git, .DS_Store) are skipped.
     */
    fun installFolder(tree: android.net.Uri): Installed {
        val resolver = context.contentResolver
        val files = LinkedHashMap<String, ByteArray>()
        var total = 0L
        fun walk(docId: String, path: String, depth: Int) {
            if (depth > 8) return
            val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            resolver.query(children, arrayOf(DOC_ID, DOC_NAME, DOC_MIME, DOC_SIZE), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0); val name = c.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    val rel = if (path.isEmpty()) name else "$path/$name"
                    if (c.getString(2) == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) { walk(id, rel, depth + 1); continue }
                    total += c.getLong(3)
                    if (total > ScriptRules.MAX_PACK_BYTES) throw ScriptRules.Rejected(ScriptRules.Report(listOf("The folder is larger than 25 MB. Pick the script's own folder, not a parent folder.")))
                    resolver.openInputStream(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id))?.use { files[rel] = it.readBytes() }
                }
            }
        }
        walk(android.provider.DocumentsContract.getTreeDocumentId(tree), "", 0)
        return installFiles(files, "folder")
    }

    /** Installs a pack shipped inside the app (assets/site_scripts/<name>/). */
    fun installAssetPack(name: String, enabled: Boolean = true): Installed {
        val base = "site_scripts/$name"
        val files = LinkedHashMap<String, ByteArray>()
        fun walk(path: String) {
            val children = context.assets.list(path).orEmpty()
            if (children.isEmpty()) runCatching { context.assets.open(path).use { files[path.removePrefix("$base/")] = it.readBytes() } }
            else children.forEach { walk("$path/$it") }
        }
        walk(base)
        return installPack(files, "pack:$name", enabled)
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

    private companion object {
        const val DOC_ID = android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID
        const val DOC_NAME = android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME
        const val DOC_MIME = android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE
        const val DOC_SIZE = android.provider.DocumentsContract.Document.COLUMN_SIZE
    }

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
