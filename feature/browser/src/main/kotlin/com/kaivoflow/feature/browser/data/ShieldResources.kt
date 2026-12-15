package com.kaivoflow.feature.browser.data

import android.content.Context
import android.util.Base64
import com.kaivoflow.core.browser.ScriptletCall
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The code behind `##+js()` scriptlets and `redirect=` stand-ins: uBlock Origin's resources (as the Ghostery
 * project publishes them, built from uBlock's source) plus Brave's own (`brave-youtube-*` fixes, cookie-notice
 * rejecters). Both download like filter lists and are kept on disk; nothing is bundled in the app.
 *
 * [script] turns a site's scriptlet calls into one page script: every function needed once, then each call in its
 * own try/catch, the way uBlock Origin injects them.
 */
@Singleton
class ShieldResources @Inject constructor(@ApplicationContext context: Context) {
    private val dir = File(context.filesDir, "browser/filters").apply { mkdirs() }
    private val uboFile = File(dir, "resources-ubo.json")
    private val braveFile = File(dir, "resources-brave.json")
    private val debounceFile = File(dir, "brave-debounce.json")
    private val cleanUrlsFile = File(dir, "brave-clean-urls.json")
    private val httpsFile = File(dir, "brave-https-exceptions.txt")
    private val otrFile = File(dir, "brave-request-otr.json")
    @Volatile var requestOtr: com.kaivoflow.core.browser.RequestOtr = com.kaivoflow.core.browser.RequestOtr.EMPTY
        private set

    /** Brave's bounce-link rules, per-site tracking parameters and https-upgrade exceptions. */
    @Volatile var debouncer: com.kaivoflow.core.browser.Debouncer = com.kaivoflow.core.browser.Debouncer.EMPTY
        private set
    @Volatile var cleanUrls: com.kaivoflow.core.browser.CleanUrls = com.kaivoflow.core.browser.CleanUrls.EMPTY
        private set
    @Volatile var httpsUpgrade: com.kaivoflow.core.browser.HttpsUpgrade = com.kaivoflow.core.browser.HttpsUpgrade.EMPTY
        private set

    /** A function-style scriptlet (uBlock): its function name, source, and the helper functions it calls. */
    private class Scriptlet(val name: String, val fnName: String?, val body: String, val deps: List<String>, val requiresTrust: Boolean)

    /** A stand-in served instead of a blocked request. */
    class Redirect(val mime: String, val bytes: ByteArray)

    @Volatile private var scriptlets: Map<String, Scriptlet> = emptyMap()
    @Volatile private var redirects: Map<String, Redirect> = emptyMap()

    private val _info = MutableStateFlow(Info())
    /** How many scriptlets and stand-ins are loaded, and when they were last fetched. */
    val info: StateFlow<Info> = _info.asStateFlow()

    data class Info(val scriptlets: Int = 0, val redirects: Int = 0, val updatedAt: Long = 0, val error: String? = null, val debounceRules: Int = 0, val cleanUrlRules: Int = 0, val httpsExceptions: Int = 0)

    /** Bumped whenever the loaded resources change, so cached page scripts are rebuilt. */
    @Volatile var version: Int = 0
        private set

    val hasResources: Boolean get() = scriptlets.isNotEmpty()

    /** Reads what is on disk (call off the main thread). */
    fun load() {
        val s = HashMap<String, Scriptlet>()
        val r = HashMap<String, Redirect>()
        runCatching { if (uboFile.exists()) parseUbo(JSONObject(uboFile.readText()), s, r) }
        runCatching { if (braveFile.exists()) parseBrave(JSONArray(braveFile.readText()), s, r) }
        scriptlets = s
        redirects = r
        runCatching { if (debounceFile.exists()) debouncer = com.kaivoflow.core.browser.Debouncer.parse(debounceFile.readText()) }
        runCatching { if (cleanUrlsFile.exists()) cleanUrls = com.kaivoflow.core.browser.CleanUrls.parse(cleanUrlsFile.readText()) }
        runCatching { if (otrFile.exists()) requestOtr = com.kaivoflow.core.browser.RequestOtr.parse(otrFile.readText()) }
        runCatching { if (httpsFile.exists()) httpsUpgrade = com.kaivoflow.core.browser.HttpsUpgrade.parse(httpsFile.readText()) }
        version++
        _info.value = Info(
            s.values.distinct().size, r.values.distinct().size, maxOf(uboFile.lastModified(), braveFile.lastModified()), _info.value.error,
            debouncer.size, cleanUrls.size, httpsUpgrade.size,
        )
    }

    /** True when the files are missing or older than [maxAgeMs]. */
    fun stale(maxAgeMs: Long): Boolean = listOf(uboFile, braveFile, debounceFile, cleanUrlsFile, httpsFile, otrFile).let { files ->
        files.any { !it.exists() } || System.currentTimeMillis() - files.minOf { it.lastModified() } > maxAgeMs
    }

    /** Downloads both resource sets (blocking; call on an IO thread). Keeps the old files if a download fails. */
    fun update() {
        val error = runCatching {
            val meta = JSONObject(fetch(GHOSTERY_META).decodeToString())
            val revisions = meta.getJSONArray("revisions")
            val latest = revisions.getString(revisions.length() - 1)
            val ubo = fetch("$GHOSTERY_BASE/$latest/list.txt")
            JSONObject(ubo.decodeToString()).getJSONArray("scriptlets") // must parse before it replaces the old copy
            replace(uboFile, ubo)
        }.exceptionOrNull()?.message
        val braveError = runCatching {
            val brave = fetch(BRAVE_RESOURCES)
            JSONArray(brave.decodeToString())
            replace(braveFile, brave)
        }.exceptionOrNull()?.message
        // Brave's own data files: debounce rules, per-site tracking parameters, https-upgrade exceptions.
        val dataError = listOf(
            Triple(debounceFile, "$BRAVE_LISTS/debounce.json", true),
            Triple(cleanUrlsFile, "$BRAVE_LISTS/clean-urls.json", true),
            Triple(httpsFile, "$BRAVE_LISTS/https-upgrade-exceptions-list.txt", false),
            Triple(otrFile, "$BRAVE_LISTS/request-otr.json", true),
        ).mapNotNull { (file, url, json) ->
            runCatching {
                val bytes = fetch(url)
                if (json) JSONArray(bytes.decodeToString())
                replace(file, bytes)
            }.exceptionOrNull()?.message
        }.firstOrNull()
        _info.value = _info.value.copy(error = error ?: braveError ?: dataError)
        load()
    }

    /** The stand-in for a `redirect=` name (aliases like `noopjs` and priorities like `:5` are understood). */
    fun redirect(name: String): Redirect? {
        val n = name.substringBefore(':')
        redirects[n]?.let { return it }
        // Old names lists still use, before resources had file extensions.
        return when {
            n.endsWith("js") -> redirects["noop.js"] ?: Redirect("application/javascript", ByteArray(0))
            n.contains("mp4") -> redirects["noop-1s.mp4"]
            n.contains("mp3") -> redirects["noop-0.1s.mp3"]
            n.contains("gif") || n.contains("png") -> redirects["1x1.gif"]
            n.contains("html") || n.contains("frame") -> redirects["noop.html"]
            else -> Redirect("text/plain", ByteArray(0))
        }
    }

    /**
     * One page script for [calls]: shared helpers once, then each call isolated so one failing scriptlet cannot
     * stop the others. `trusted-` (and other trust-only) scriptlets run only for calls from trusted lists.
     */
    fun script(calls: List<ScriptletCall>): String {
        if (calls.isEmpty()) return ""
        val table = scriptlets
        val functions = LinkedHashMap<String, String>()
        val invocations = StringBuilder()
        fun addWithDeps(s: Scriptlet, seen: MutableSet<String>) {
            if (!seen.add(s.name)) return
            functions.putIfAbsent(s.name, s.body)
            s.deps.forEach { d -> table[d]?.let { addWithDeps(it, seen) } }
        }
        for (call in calls) {
            val s = table[call.resourceName] ?: table[call.name] ?: continue
            if (s.requiresTrust && !call.trusted) continue
            if (s.fnName != null) {
                addWithDeps(s, HashSet())
                invocations.append("try{").append(s.fnName).append('(')
                    .append(call.args.joinToString(",") { JSONObject.quote(it) }).append(");}catch(e){}\n")
            } else {
                // Brave's resources are plain scripts, optionally with {{1}}…{{n}} placeholders for the arguments.
                var body = s.body
                call.args.forEachIndexed { i, a -> body = body.replace("{{${i + 1}}}", jsEscape(a)) }
                invocations.append("try{(function(){\n").append(body).append("\n})();}catch(e){}\n")
            }
        }
        if (invocations.isEmpty()) return ""
        return buildString {
            append("(function(){\nif(window.__kaivoScriptlets)return;window.__kaivoScriptlets=1;\nvar scriptletGlobals={};\n")
            functions.values.forEach { append(it).append('\n') }
            append(invocations)
            append("})();")
        }
    }

    private fun parseUbo(json: JSONObject, s: MutableMap<String, Scriptlet>, r: MutableMap<String, Redirect>) {
        val list = json.getJSONArray("scriptlets")
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            val body = o.optString("body")
            val deps = o.optJSONArray("dependencies")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
            val fn = FN.find(body)?.groupValues?.get(1)
            val sc = Scriptlet(o.getString("name"), fn, body, deps, o.optBoolean("requiresTrust", false) || o.getString("name").startsWith("trusted-"))
            s[sc.name] = sc
            o.optJSONArray("aliases")?.let { a -> for (j in 0 until a.length()) s[a.getString(j)] = sc }
        }
        val reds = json.optJSONArray("redirects") ?: return
        for (i in 0 until reds.length()) {
            val o = reds.getJSONObject(i)
            val type = o.optString("contentType", "text/plain")
            val body = o.optString("body")
            val bytes = if (type.contains(";base64")) runCatching { Base64.decode(body, Base64.DEFAULT) }.getOrDefault(ByteArray(0)) else body.toByteArray()
            val red = Redirect(type.substringBefore(';'), bytes)
            r[o.getString("name")] = red
            o.optJSONArray("aliases")?.let { a -> for (j in 0 until a.length()) r[a.getString(j)] = red }
        }
    }

    private fun parseBrave(list: JSONArray, s: MutableMap<String, Scriptlet>, r: MutableMap<String, Redirect>) {
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            val name = o.getString("name")
            val mime = o.optJSONObject("kind")?.optString("mime").orEmpty()
            val bytes = runCatching { Base64.decode(o.optString("content"), Base64.DEFAULT) }.getOrNull() ?: continue
            val aliases = o.optJSONArray("aliases")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
            if (mime == "application/javascript" && name.endsWith(".js")) {
                // uBlock's copy wins when both have one (it is the newer, function-style version).
                val sc = Scriptlet(name, null, bytes.decodeToString(), emptyList(), requiresTrust = false)
                (listOf(name) + aliases).forEach { s.putIfAbsent(it, sc) }
                (listOf(name) + aliases).forEach { r.putIfAbsent(it, Redirect("application/javascript", bytes)) }
            } else if (mime.isNotEmpty()) {
                val red = Redirect(mime, bytes)
                (listOf(name) + aliases).forEach { r.putIfAbsent(it, red) }
            }
        }
    }

    private fun fetch(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) KaivoBrowser")
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.size < 64) error("Empty file")
            return bytes
        } finally {
            conn.disconnect()
        }
    }

    private fun replace(target: File, bytes: ByteArray) {
        val tmp = File(target.path + ".tmp")
        tmp.writeBytes(bytes)
        target.delete()
        tmp.renameTo(target)
    }

    private fun jsEscape(s: String): String = JSONObject.quote(s).removeSurrounding("\"")

    companion object {
        private val FN = Regex("""^\s*function\s+([A-Za-z0-9_$]+)\s*\(""")
        private const val GHOSTERY_BASE = "https://cdn.ghostery.com/adblocker/resources/ublock-resources-json"
        private const val GHOSTERY_META = "$GHOSTERY_BASE/metadata.json"
        private const val BRAVE_LISTS = "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists"
        private const val BRAVE_RESOURCES = "https://raw.githubusercontent.com/brave/adblock-resources/master/dist/resources.json"
    }
}
