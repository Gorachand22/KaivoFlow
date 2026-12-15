package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

// region Site scripts

/**
 * A site script: JavaScript kept outside the app's code, so it can be fixed the day a website changes its layout.
 * It runs on pages whose address matches. Scripts written for Chrome extensions (content scripts using
 * `chrome.runtime` / `chrome.storage`) run unchanged through the browser's compatibility layer.
 */
@Serializable
data class SiteScript(
    val id: String,
    val name: String,
    val matches: List<String>,
    val excludes: List<String> = emptyList(),
    /** File names inside the script's folder, injected in order. */
    val js: List<String> = listOf("script.js"),
    val css: List<String> = emptyList(),
    val enabled: Boolean = true,
    val version: String = "1.0",
    val description: String = "",
    val author: String = "",
    /** Where it came from: "file", "zip", "url:<address>", "pack:<name>", "new". */
    val source: String = "new",
    /** Folder under Download/KaivoFlow its downloads go to. */
    val downloadFolder: String = "",
    val installedAt: Long = 0,
    val updatedAt: Long = 0,
    /** Group shown in the menu (for example the extension it came from). */
    val pack: String = "",
    /** Folder holding its files; scripts from one extension share one. Empty = its own id. */
    val folder: String = "",
) {
    val dir: String get() = folder.ifBlank { id }

    fun appliesTo(url: String): Boolean =
        enabled && matches.any { UrlPattern.matches(it, url) } && excludes.none { UrlPattern.matches(it, url) }
}

/** One content-script entry of a Chrome extension manifest. */
data class ExtensionEntry(val matches: List<String>, val excludes: List<String>, val js: List<String>, val css: List<String>)

/** What the browser needs from a Chrome extension's manifest.json to run its content scripts. */
data class ExtensionInfo(val name: String, val version: String, val description: String, val author: String, val entries: List<ExtensionEntry>)

object ExtensionManifest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String): ExtensionInfo? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        fun str(k: String) = root[k]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
        fun list(o: JsonObject, k: String) = (o[k] as? JsonArray)?.mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
        val entries = (root["content_scripts"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val js = list(o, "js")
            if (js.isEmpty()) return@mapNotNull null
            ExtensionEntry(list(o, "matches"), list(o, "exclude_matches"), js, list(o, "css"))
        }.orEmpty()
        if (entries.isEmpty()) return null
        val name = str("name").takeUnless { it.startsWith("__MSG_") } ?: "Extension"
        return ExtensionInfo(name, str("version").ifBlank { "1.0" }, str("description").takeUnless { it.startsWith("__MSG_") }.orEmpty(), str("author"), entries)
    }

    /** A short readable label for an entry, from its first match ("instagram.com"). */
    fun label(entry: ExtensionEntry): String {
        val m = entry.matches.firstOrNull().orEmpty()
        return Regex("^(?:\\*|https?)://(?:\\*\\.)?([^/]+)").find(m)?.groupValues?.get(1) ?: entry.js.first().substringAfterLast('/').substringBeforeLast('.')
    }
}

/** Reads a user-script style header (`// @name`, `@match`, `@include`, `@exclude`, `@version`, `@description`). */
object ScriptHeader {
    fun read(code: String, id: String, fallbackName: String): SiteScript {
        val header = Regex("//\\s*==UserScript==(.*?)//\\s*==/UserScript==", RegexOption.DOT_MATCHES_ALL).find(code)?.groupValues?.get(1).orEmpty()
        fun values(key: String) = Regex("//\\s*@$key\\s+(.+)").findAll(header).map { it.groupValues[1].trim() }.toList()
        return SiteScript(
            id = id,
            name = values("name").firstOrNull() ?: fallbackName,
            matches = (values("match") + values("include")).ifEmpty { listOf("*") },
            excludes = values("exclude"),
            version = values("version").firstOrNull() ?: "1.0",
            description = values("description").firstOrNull().orEmpty(),
            author = values("author").firstOrNull().orEmpty(),
        )
    }

    /** A starter for "New script", showing the Kaivo helpers. */
    fun template(host: String?): String = """
        // ==UserScript==
        // @name        My ${host ?: "site"} script
        // @match       *://${host?.let { "*.$it" } ?: "*"}/*
        // @version     1.0
        // ==/UserScript==
        //
        // Runs on every matching page. Helpers:
        //   Kaivo.download(url, fileName, folder)  -> Promise (resolves when the file is saved)
        //   Kaivo.downloadAll([{url, name}], folder, onEach) -> Promise, one by one
        //   Kaivo.toast(text)        Kaivo.storage.get(key) / set(key, value)
        //   Kaivo.button(label, onClick)  adds a floating button to the page
        //   Kaivo.fetchText(url) -> Promise<string> (no CORS limits, uses the site's cookies)

        Kaivo.button('Save all images', async () => {
          const imgs = [...document.images].map(i => i.currentSrc || i.src).filter(u => u.startsWith('http'));
          await Kaivo.downloadAll(imgs.map((u, i) => ({ url: u, name: 'image-' + (i + 1) })), location.hostname);
          Kaivo.toast('Saved ' + imgs.length + ' images');
        });
    """.trimIndent()
}

// endregion
