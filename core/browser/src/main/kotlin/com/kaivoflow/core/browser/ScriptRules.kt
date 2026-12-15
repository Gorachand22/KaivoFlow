package com.kaivoflow.core.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * What a script someone adds must look like, checked before anything is installed.
 *
 * Three shapes are accepted:
 *  - **One script** (`.js` / `.user.js`): a header block naming it and the sites it runs on.
 *  - **A folder (or `.zip`) of scripts**: every `.js` file in it follows the one-script rule.
 *  - **A script pack** (a folder or `.zip` with `manifest.json`, the shape of a Chrome extension): its
 *    `content_scripts` list the files and sites. Only those scripts run; background pages, popups and options pages
 *    are skipped, because the phone's WebView has no extension engine.
 *
 * Problems stop the install and are shown to the person in plain words; notes are installed anyway and only shown.
 */
object ScriptRules {
    const val MAX_SCRIPT_BYTES = 2 * 1024 * 1024
    const val MAX_PACK_BYTES = 25 * 1024 * 1024

    /** The result of a check: [problems] block the install, [notes] are only shown. */
    data class Report(val problems: List<String>, val notes: List<String> = emptyList()) {
        val ok: Boolean get() = problems.isEmpty()
    }

    /** Thrown by installers when [report] has problems, so the UI can list each one. */
    class Rejected(val report: Report) : IllegalArgumentException(report.problems.joinToString("\n"))

    // region One script

    fun checkScript(code: String, fileName: String = "script.js"): Report {
        val problems = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val lower = fileName.lowercase()
        if (lower.endsWith(".zip")) return Report(listOf("This is a .zip file. Add it with \"Folder or .zip\" instead of \"Script file\"."))
        if (!lower.endsWith(".js") && !lower.endsWith(".txt") && '.' in lower.substringAfterLast('/')) {
            problems += "\"$fileName\" is not a JavaScript file. Scripts must end in .js (for example my-script.user.js)."
        }
        if (code.encodeToByteArray().size > MAX_SCRIPT_BYTES) problems += "The script is larger than 2 MB."
        if (code.contains('\u0000')) return Report(problems + "This file is not text. Pick the .js file itself.")
        val header = HEADER.find(code)
        if (header == null) {
            problems += "The header is missing. The file must start with // ==UserScript== and end the header with // ==/UserScript==."
            return Report(problems)
        }
        val body = code.substring(header.range.last + 1)
        val values = headerValues(header.groupValues[1])
        if (values["name"].isNullOrEmpty()) problems += "Add a name to the header:  // @name  My script"
        val matches = values["match"].orEmpty() + values["include"].orEmpty()
        if (matches.isEmpty()) problems += "Say which sites it runs on:  // @match  *://*.example.com/*"
        matches.forEach { m -> patternProblem(m)?.let { problems += it } }
        if (body.isBlank()) problems += "The script has a header but no code under it."
        if (!values["require"].isNullOrEmpty()) notes += "@require is not supported: put the library's code inside the script instead."
        values["grant"].orEmpty().filter { it.startsWith("GM") }.takeIf { it.isNotEmpty() }?.let {
            notes += "GM_ functions (${it.take(3).joinToString()}) are not available. Use the Kaivo helpers: Kaivo.download, Kaivo.storage, Kaivo.fetchText."
        }
        if (values["run-at"].orEmpty().any { it == "document-start" }) notes += "Scripts run once the page has loaded, not at document-start."
        return Report(problems, notes)
    }

    // endregion

    // region Folder of scripts

    /** The `.js` files of a folder or zip without manifest.json: at its top, or inside its one top folder. */
    fun scriptFiles(paths: Collection<String>): List<String> =
        paths.filter { it.endsWith(".js", ignoreCase = true) && it.count { c -> c == '/' } <= 1 }.sorted()

    /** A folder or zip without manifest.json: each `.js` file must be a valid single script; problems name the file. */
    fun checkScriptFolder(files: Map<String, ByteArray>): Report {
        if (files.isEmpty()) return Report(listOf("The folder is empty."))
        val js = scriptFiles(files.keys)
        if (js.isEmpty()) return Report(listOf("No script here: the folder has no .js file and no manifest.json. Pick the folder your script files are in."))
        val reports = js.map { f -> f.substringAfterLast('/') to checkScript(files.getValue(f).decodeToString(), f.substringAfterLast('/')) }
        return Report(
            reports.flatMap { (f, r) -> r.problems.map { "$f: $it" } },
            reports.flatMap { (f, r) -> r.notes.map { "$f: $it" } },
        )
    }

    // endregion

    // region Script pack (manifest.json)

    /** [files] maps each path in the folder or zip ("my-ext/manifest.json") to its bytes. */
    fun checkPack(files: Map<String, ByteArray>): Report {
        if (files.isEmpty()) return Report(listOf("The folder is empty."))
        val total = files.values.sumOf { it.size.toLong() }
        if (total > MAX_PACK_BYTES) return Report(listOf("The script pack is larger than 25 MB."))
        val manifestPath = manifestPath(files.keys)
            ?: return Report(listOf("manifest.json is missing. It must sit in the top folder of the pack, next to its scripts."))
        val prefix = manifestPath.removeSuffix("manifest.json")
        val text = files.getValue(manifestPath).decodeToString()
        val root = runCatching { json.parseToJsonElement(text) }.fold(
            onSuccess = { it as? JsonObject ?: return Report(listOf("manifest.json must be one JSON object { … }.")) },
            onFailure = { e -> return Report(listOf("manifest.json is not valid JSON: ${e.message?.lineSequence()?.firstOrNull()?.take(140) ?: "check commas and quotes"}.")) },
        )
        val problems = mutableListOf<String>()
        val notes = mutableListOf<String>()
        fun str(k: String) = (root[k] as? JsonPrimitive)?.contentOrNull.orEmpty()

        val mv = (root["manifest_version"] as? JsonPrimitive)?.intOrNull
        if (mv == null) problems += "Add \"manifest_version\": 3 to manifest.json."
        else if (mv !in 2..3) problems += "manifest_version $mv is not supported (use 2 or 3)."
        if (str("name").isBlank()) problems += "Add a \"name\" to manifest.json."
        if (str("version").isBlank()) notes += "No \"version\" in manifest.json; it shows as 1.0."

        val scripts = root["content_scripts"] as? JsonArray
        if (scripts == null || scripts.isEmpty()) {
            problems += "manifest.json has no \"content_scripts\". On a phone only content scripts run, so at least one is needed."
        } else {
            val present = files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
            scripts.forEachIndexed { i, el ->
                val o = el as? JsonObject
                val where = "content_scripts #${i + 1}"
                if (o == null) { problems += "$where must be an object { \"matches\": […], \"js\": […] }."; return@forEachIndexed }
                val matches = strings(o, "matches")
                val js = strings(o, "js")
                val css = strings(o, "css")
                if (matches.isEmpty()) problems += "$where needs \"matches\", the sites it runs on (for example \"*://*.example.com/*\")."
                matches.forEach { m -> patternProblem(m)?.let { problems += "$where: $it" } }
                if (js.isEmpty()) problems += "$where lists no \"js\" files to run."
                (js + css).filterNot { it.trimStart('/') in present }.forEach { problems += "$where lists \"$it\", but that file is not in the folder." }
                if ((o["all_frames"] as? JsonPrimitive)?.contentOrNull == "true") notes += "all_frames is ignored: scripts run in the main page only."
                if ((o["run_at"] as? JsonPrimitive)?.contentOrNull == "document_start") notes += "run_at document_start is treated as document_idle (after the page loads)."
                if ((o["world"] as? JsonPrimitive)?.contentOrNull == "MAIN") notes += "world: MAIN is the only world here; scripts share the page's JavaScript."
            }
        }
        val ignored = buildList {
            if (root["background"] != null) add("background")
            if (root["action"] != null || root["browser_action"] != null || root["page_action"] != null) add("toolbar popup")
            if (root["options_page"] != null || root["options_ui"] != null) add("options page")
            if (root["side_panel"] != null) add("side panel")
            if (root["devtools_page"] != null) add("devtools page")
        }
        if (ignored.isNotEmpty()) notes += "Not available on a phone, so skipped: ${ignored.joinToString()}. Content scripts still run."
        return Report(problems, notes.distinct())
    }

    /** The shallowest manifest.json: at the top, or inside the zip's one top folder. */
    fun manifestPath(paths: Collection<String>): String? =
        paths.filter { it == "manifest.json" || it.endsWith("/manifest.json") }.minByOrNull { it.count { c -> c == '/' } }
            ?.takeIf { it.count { c -> c == '/' } <= 1 }

    // endregion

    /** Why [pattern] can't be used as a site pattern, or null when it's fine. */
    fun patternProblem(pattern: String): String? {
        val p = pattern.trim()
        if (p == "<all_urls>" || p == "*") return null
        if (p.startsWith("/") && p.endsWith("/") && p.length > 2) {
            return if (runCatching { Regex(p.substring(1, p.length - 1)) }.isSuccess) null else "\"$p\" is not a valid regular expression."
        }
        val m = Regex("^(\\*|https?|file)://(\\*|(?:\\*\\.)?[^/*]+)(/.*)$").find(p)
            ?: return "\"$p\" is not a valid site pattern. Use scheme://host/path, for example *://*.example.com/*"
        if (m.groupValues[1] == "file") return "\"$p\": local files can't be matched, only web pages."
        return null
    }

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }
    private val HEADER = Regex("//\\s*==UserScript==(.*?)//\\s*==/UserScript==", RegexOption.DOT_MATCHES_ALL)

    private fun headerValues(header: String): Map<String, List<String>> =
        Regex("//\\s*@([\\w-]+)(?:[ \\t]+(.*))?").findAll(header)
            .groupBy({ it.groupValues[1].lowercase() }, { it.groupValues[2].trim() })
            .mapValues { (_, v) -> v.filter { it.isNotEmpty() } }

    private fun strings(o: JsonObject, k: String): List<String> =
        (o[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.isNotBlank() } }.orEmpty()
}
