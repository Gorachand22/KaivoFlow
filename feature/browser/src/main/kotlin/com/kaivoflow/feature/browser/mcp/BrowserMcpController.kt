package com.kaivoflow.feature.browser.mcp

import android.graphics.Bitmap
import com.kaivoflow.core.browser.BrowserTab
import com.kaivoflow.core.browser.TabsState
import com.kaivoflow.feature.browser.engine.BrowserEngine
import com.kaivoflow.feature.browser.engine.DevLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume

/** Supplies the current tab state and routes user-visible tab mutations through BrowserViewModel. */
interface BrowserMcpSession {
    fun snapshot(): TabsState
    suspend fun selectTab(tabId: String): Boolean
    suspend fun closeTab(tabId: String): Boolean
    suspend fun openTab(url: String, groupId: String): String?
}

/**
 * Executes Browser MCP operations against KaivoFlow's real BrowserEngine.
 * Every lookup is re-authorized against the latest TabsState; tab IDs are never trusted on their own.
 */
class BrowserMcpController(
    private val engine: BrowserEngine,
    private val session: BrowserMcpSession,
) : BrowserMcpHost {

    override suspend fun execute(groupId: String, tool: String, arguments: JSONObject): JSONObject {
        if (groupId.isBlank()) return failure("Invalid group session")
        return when (tool) {
            "browser" -> browser(groupId, arguments)
            "inspect" -> inspect(groupId, arguments)
            "interact" -> interact(groupId, arguments)
            "debug" -> debug(groupId, arguments)
            "configure" -> configure(groupId, arguments)
            else -> failure("Unsupported tool")
        }
    }

    private fun members(groupId: String): List<BrowserTab> =
        session.snapshot().tabs.filter { it.groupId == groupId && !it.incognito }

    private fun authorized(groupId: String, id: String?): BrowserTab? =
        id?.takeIf { it.isNotBlank() }?.let { key -> members(groupId).firstOrNull { it.id == key } }

    private fun failure(message: String) = JSONObject().put("error", message)

    private suspend fun configure(groupId: String, args: JSONObject): JSONObject {
        val tab = authorized(groupId, args.optString("tab")) ?: return failure("Tab not found in this group")
        if (args.optString("operation") != "get") {
            return failure("Only read-only configuration inspection is currently supported")
        }
        val result = evaluate(tab, tab.id, BrowserMcpScripts.PAGE_SCRIPT) ?: return failure("Page configuration unavailable")
        return JSONObject()
            .put("configuration", parseJson(result, 3000))
            .put("note", "Viewport and page metadata are reported; mutating emulation settings is intentionally not exposed yet.")
    }

    private suspend fun browser(groupId: String, args: JSONObject): JSONObject {
        return when (args.optString("operation")) {
            "list" -> {
                val snap = session.snapshot()
                val tabs = JSONArray()
                snap.tabs.filter { it.groupId == groupId && !it.incognito }.forEach { tab ->
                    tabs.put(
                        JSONObject()
                            .put("id", tab.id)
                            .put("title", tab.title.take(160))
                            .put("url", safeUrl(tab.url))
                            .put("active", tab.id == snap.selectedId)
                            .put("loading", engine.isLoading(tab.id))
                            .put("sleeping", engine.isAsleep(tab.id)),
                    )
                }
                JSONObject().put("tabs", tabs).put("count", tabs.length())
            }
            "open" -> {
                val url = args.optString("url")
                if (!url.startsWith("https://") && !url.startsWith("http://")) {
                    return failure("Only HTTP(S) URLs are allowed")
                }
                val id = session.openTab(url, groupId) ?: return failure("Could not open tab in this group")
                val shouldSelect = args.optBoolean("select", false)
                if (shouldSelect) session.selectTab(id)
                val waitUntil = args.optString("waitUntil", "none")
                val out = JSONObject().put("tab", id).put("opened", true)
                if (shouldSelect) out.put("selected", true)
                if (waitUntil != "none" && waitUntil.isNotBlank()) {
                    val tab = authorized(groupId, id)
                    if (tab != null) {
                        val loaded = waitForNavigation(tab.id, args.optInt("timeoutMs", 15_000).coerceIn(250, 20_000), waitUntil)
                        out.put("loaded", loaded)
                    }
                }
                out
            }
            "batch" -> browserBatch(groupId, args)
            else -> {
                val id = args.optString("tab")
                val tab = authorized(groupId, id) ?: return failure("Tab not found in this group")
                when (args.optString("operation")) {
                    "select" -> JSONObject().put("selected", session.selectTab(id))
                    "close" -> JSONObject().put("closed", session.closeTab(id))
                    "navigate" -> {
                        val url = args.optString("url")
                        if (!url.startsWith("https://") && !url.startsWith("http://")) {
                            return failure("Only HTTP(S) URLs are allowed")
                        }
                        withContext(Dispatchers.Main.immediate) {
                            engine.obtain(tab)
                            engine.load(id, url)
                        }
                        val out = JSONObject().put("navigating", true).put("url", safeUrl(url))
                        val waitUntil = args.optString("waitUntil", "none")
                        if (waitUntil != "none" && waitUntil.isNotBlank()) {
                            out.put("loaded", waitForNavigation(id, args.optInt("timeoutMs", 15_000).coerceIn(250, 20_000), waitUntil))
                        }
                        out
                    }
                    "reload", "back", "forward", "stop" -> withContext(Dispatchers.Main.immediate) {
                        val view = engine.obtain(tab)
                        when (args.optString("operation")) {
                            "reload" -> view.reload()
                            "back" -> if (view.canGoBack()) view.goBack()
                            "forward" -> if (view.canGoForward()) view.goForward()
                            "stop" -> view.stopLoading()
                        }
                        JSONObject().put("ok", true).put("url", safeUrl(view.url.orEmpty()))
                    }
                    "wait" -> waitOperation(tab, args)
                    else -> failure("Unsupported browser operation")
                }
            }
        }
    }

    private suspend fun browserBatch(groupId: String, args: JSONObject): JSONObject {
        val action = args.optString("action").ifBlank { "page" }
        if (action !in setOf("snapshot", "page", "reload", "navigate", "evaluate", "wait")) {
            return failure("Unsupported batch action: $action")
        }
        val groupMembers = members(groupId)
        val requestedIds = args.optJSONArray("tabs")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet()
        }
        val targets = if (requestedIds.isNullOrEmpty()) groupMembers else groupMembers.filter { it.id in requestedIds }
        if (targets.isEmpty()) return failure("No matching tabs in this group")
        val limited = targets.take(12)
        val compact = args.optBoolean("compact", true)
        val timeout = args.optInt("timeoutMs", 12_000).coerceIn(250, 20_000)

        val results = coroutineScope {
            limited.map { tab ->
                async {
                    val item = JSONObject().put("tab", tab.id).put("title", tab.title.take(100))
                    val payload = when (action) {
                        "page" -> {
                            val raw = evaluate(tab, tab.id, BrowserMcpScripts.PAGE_SCRIPT)
                            if (raw == null) failure("Page unavailable") else JSONObject().put("page", parseJson(raw, 2000))
                        }
                        "snapshot" -> {
                            val raw = evaluate(tab, tab.id, BrowserMcpScripts.snapshotScript("", compact))
                            if (raw == null) failure("Snapshot unavailable") else {
                                val parsed = parseJsonObject(raw)
                                parsed.remove("marks")
                                if (compact) parsed.remove("elements")
                                parsed
                            }
                        }
                        "reload" -> {
                            withContext(Dispatchers.Main.immediate) { engine.obtain(tab).reload() }
                            JSONObject().put("reloaded", true)
                        }
                        "navigate" -> {
                            val url = args.optString("url")
                            if (!url.startsWith("https://") && !url.startsWith("http://")) failure("Only HTTP(S) URLs allowed")
                            else {
                                withContext(Dispatchers.Main.immediate) {
                                    engine.obtain(tab)
                                    engine.load(tab.id, url)
                                }
                                JSONObject().put("navigating", true).put("url", safeUrl(url))
                            }
                        }
                        "evaluate" -> {
                            val script = args.optString("script")
                            if (script.isBlank() || script.length > 12_000) failure("Script empty or exceeds 12 KB")
                            else {
                                val raw = evaluate(tab, tab.id, script)
                                if (raw == null) failure("Evaluation unavailable") else JSONObject().put("result", parseJson(raw, 4000))
                            }
                        }
                        "wait" -> waitOperation(tab, args.put("timeoutMs", timeout))
                        else -> failure("Unsupported batch action")
                    }
                    item.put("result", payload)
                }
            }.awaitAll()
        }
        return JSONObject().put("action", action).put("count", results.size).put("results", JSONArray(results))
    }

    private suspend fun waitOperation(tab: BrowserTab, args: JSONObject): JSONObject {
        val timeout = args.optInt("timeoutMs", 10_000).coerceIn(250, 20_000)
        val selector = args.optString("selector").trim()
        val text = args.optString("text").trim()
        val started = System.currentTimeMillis()
        if (selector.isEmpty() && text.isEmpty()) {
            val done = waitForNavigation(tab.id, timeout, args.optString("waitUntil", "load"))
            return JSONObject().put("loaded", done).put("elapsedMs", System.currentTimeMillis() - started)
        }
        val script = BrowserMcpScripts.waitForScript(selector, text)
        var matched = false
        while (System.currentTimeMillis() - started < timeout) {
            val raw = evaluateQuick(tab.id, script)
            if (raw == "true") {
                matched = true
                break
            }
            delay(180)
        }
        return JSONObject().put("matched", matched).put("elapsedMs", System.currentTimeMillis() - started)
            .also { if (!matched) it.put("error", "Timed out waiting for selector/text") }
    }

    private suspend fun waitForNavigation(tabId: String, timeoutMs: Int, waitUntil: String): Boolean {
        val started = System.currentTimeMillis()
        delay(80)
        while (engine.isLoading(tabId) && System.currentTimeMillis() - started < timeoutMs) {
            delay(150)
        }
        if (waitUntil == "network_idle" && !engine.isLoading(tabId)) {
            delay(350)
        }
        return !engine.isLoading(tabId)
    }

    private suspend fun inspect(groupId: String, args: JSONObject): JSONObject {
        val id = args.optString("tab")
        val tab = authorized(groupId, id) ?: return failure("Tab not found in this group")
        val op = args.optString("operation")
        if (op == "snapshot") {
            return runSnapshot(
                tab = tab,
                selector = args.optString("selector"),
                compact = args.optBoolean("compact", true),
                imageMode = args.optString("image", "none").lowercase(),
                format = args.optString("format", "jpeg"),
                quality = args.optInt("quality", 65),
                maxChars = args.optInt("maxChars", 14_000).coerceIn(1000, 30_000),
            )
        }
        if (op == "screenshot") {
            return runScreenshot(
                tab = tab,
                marked = args.optBoolean("marked", false),
                ref = args.optString("ref"),
                selector = args.optString("selector"),
                format = args.optString("format", "jpeg"),
                quality = args.optInt("quality", 65),
            )
        }
        val script = when (op) {
            "page" -> BrowserMcpScripts.PAGE_SCRIPT
            "html" -> "(()=>{if(!document.documentElement)return '';const c=document.documentElement.cloneNode(true);c.querySelectorAll('input,textarea').forEach(e=>{e.removeAttribute('value');e.textContent=''});c.querySelectorAll('script').forEach(e=>e.textContent='/* script omitted */');return c.outerHTML.slice(0," + args.optInt("maxChars", 12_000).coerceIn(1000, 30_000) + ")})()"
            "element" -> "(()=>{const e=window.__kfDevRefs&&window.__kfDevRefs[" + JSONObject.quote(args.optString("ref")) + "];return e?({tag:e.tagName,id:e.id,classes:String(e.className||'').slice(0,200),text:(e.innerText||e.textContent||'').trim().slice(0,500),html:(()=>{const c=e.cloneNode(true);if(c.matches&&c.matches('input,textarea')){c.removeAttribute('value');c.textContent=''}c.querySelectorAll&&c.querySelectorAll('input,textarea').forEach(x=>{x.removeAttribute('value');x.textContent=''});c.querySelectorAll&&c.querySelectorAll('script').forEach(x=>x.textContent='');return c.outerHTML.slice(0,1500)})(),rect:(()=>{const r=e.getBoundingClientRect();return {x:r.x,y:r.y,width:r.width,height:r.height}})()}):{error:'Unknown or expired element ref'}})()"
            "css" -> "(()=>{const e=window.__kfDevRefs&&window.__kfDevRefs[" + JSONObject.quote(args.optString("ref")) + "];if(!e)return {error:'Unknown or expired element ref'};const s=getComputedStyle(e);return {display:s.display,visibility:s.visibility,position:s.position,color:s.color,backgroundColor:s.backgroundColor,font:s.font,fontSize:s.fontSize,width:s.width,height:s.height,margin:s.margin,padding:s.padding}})()"
            else -> return failure("Unsupported inspect operation")
        }
        val raw = evaluate(tab, id, script) ?: return failure("Page evaluation unavailable")
        return JSONObject().put("result", parseJson(raw, args.optInt("maxChars", 12_000).coerceIn(1000, 30_000)))
    }

    private suspend fun runSnapshot(
        tab: BrowserTab,
        selector: String,
        compact: Boolean,
        imageMode: String,
        format: String,
        quality: Int,
        maxChars: Int,
    ): JSONObject {
        val raw = evaluate(tab, tab.id, BrowserMcpScripts.snapshotScript(selector, compact))
            ?: return failure("Page evaluation unavailable")
        val snapObj = parseJsonObject(raw)
        val marksArray = snapObj.optJSONArray("marks")
        val vw = snapObj.optDouble("vw", 0.0).toFloat()
        val vh = snapObj.optDouble("vh", 0.0).toFloat()
        snapObj.remove("marks")
        if (compact) snapObj.remove("elements")

        val tree = snapObj.optString("tree")
        if (tree.length > maxChars) snapObj.put("tree", tree.take(maxChars) + "\n…(truncated)")

        val out = JSONObject().put("result", snapObj)
        if (imageMode == "marked" || imageMode == "plain") {
            val captured = withContext(Dispatchers.Main.immediate) {
                engine.obtain(tab)
                engine.capture(tab.id)
            }
            if (captured != null) {
                val toEncode = if (imageMode == "marked") {
                    BrowserMcpVisualizer.drawSetOfMarks(captured, parseMarks(marksArray), vw, vh).also { captured.recycle() }
                } else {
                    captured
                }
                val encoded = try {
                    BrowserMcpVisualizer.encode(toEncode, format = format, quality = quality)
                } finally {
                    toEncode.recycle()
                }
                if (encoded != null) {
                    out.put("imageBase64", encoded.base64)
                        .put("mimeType", encoded.mimeType)
                        .put("width", encoded.width)
                        .put("height", encoded.height)
                        .put("marked", imageMode == "marked")
                }
            }
        }
        return out
    }

    private suspend fun runScreenshot(
        tab: BrowserTab,
        marked: Boolean,
        ref: String,
        selector: String,
        format: String,
        quality: Int,
    ): JSONObject {
        var marks: List<BrowserMcpVisualizer.MarkBox> = emptyList()
        var vw = 0f
        var vh = 0f
        var cropBox: BrowserMcpVisualizer.MarkBox? = null

        if (marked || ref.isNotBlank() || selector.isNotBlank()) {
            val raw = evaluate(tab, tab.id, BrowserMcpScripts.snapshotScript(selector, true))
            if (raw != null) {
                val obj = parseJsonObject(raw)
                vw = obj.optDouble("vw", 0.0).toFloat()
                vh = obj.optDouble("vh", 0.0).toFloat()
                marks = parseMarks(obj.optJSONArray("marks"))
                if (ref.isNotBlank()) cropBox = marks.firstOrNull { it.ref == ref }
            }
        }
        val captured = withContext(Dispatchers.Main.immediate) {
            engine.obtain(tab)
            engine.capture(tab.id)
        } ?: return failure("Screenshot unavailable: tab has no rendered surface (select the tab first if it is sleeping)")

        val cropped = if (cropBox != null) {
            BrowserMcpVisualizer.cropRegion(captured, cropBox, vw, vh).also { captured.recycle() }
        } else {
            captured
        }
        val annotated = if (marked && cropBox == null && marks.isNotEmpty()) {
            BrowserMcpVisualizer.drawSetOfMarks(cropped, marks, vw, vh).also { cropped.recycle() }
        } else {
            cropped
        }
        val encoded = try {
            BrowserMcpVisualizer.encode(annotated, format = format, quality = quality)
        } finally {
            annotated.recycle()
        } ?: return failure("Screenshot exceeds the MCP image budget")

        return JSONObject()
            .put("imageBase64", encoded.base64)
            .put("mimeType", encoded.mimeType)
            .put("width", encoded.width)
            .put("height", encoded.height)
            .put("marked", marked && cropBox == null && marks.isNotEmpty())
    }

    private suspend fun interact(groupId: String, args: JSONObject): JSONObject {
        val id = args.optString("tab")
        val tab = authorized(groupId, id) ?: return failure("Tab not found in this group")
        val actions = args.optJSONArray("operations") ?: return failure("operations must be an array")
        if (actions.length() == 0 || actions.length() > 16) return failure("Batch must contain 1-16 actions")
        val results = JSONArray()
        var failedMessage: String? = null

        for (index in 0 until actions.length()) {
            val action = actions.optJSONObject(index) ?: return failure("Invalid action at index $index")
            val op = action.optString("op")
            if (op == "wait") {
                val ms = action.optInt("ms", 0)
                val waitResult = if (ms > 0 && action.optString("selector").isBlank() && action.optString("text").isBlank()) {
                    delay(ms.coerceIn(50, 10_000).toLong())
                    JSONObject().put("waitedMs", ms.coerceIn(50, 10_000))
                } else {
                    waitOperation(tab, action)
                }
                results.put(JSONObject().put("index", index).put("op", op).put("result", waitResult))
                if (waitResult.has("error")) {
                    failedMessage = waitResult.optString("error")
                    break
                }
                continue
            }

            val script = BrowserMcpScripts.interactStepScript(
                op = op,
                target = action.optString("target"),
                value = action.optString("value").take(8000),
                key = action.optString("key").take(32),
                deltaX = action.optInt("deltaX", 0),
                deltaY = action.optInt("deltaY", 500),
            )
            val raw = evaluate(tab, id, script) ?: return failure("Page evaluation failed at action $index")
            val result = parseJson(raw, 2000)
            results.put(JSONObject().put("index", index).put("op", op).put("result", result))
            if (result is JSONObject && result.has("error")) {
                failedMessage = result.optString("error")
                break
            }
        }

        val waitAfter = args.optString("waitAfter", "none")
        if (failedMessage == null && waitAfter != "none" && waitAfter.isNotBlank()) {
            waitForNavigation(id, 10_000, waitAfter)
        }

        val out = JSONObject()
            .put("results", results)
            .put("completed", results.length())
        if (failedMessage != null) out.put("error", failedMessage)

        val includeSnap = args.optBoolean("includeSnapshot", false)
        val snapImage = args.optString("snapshotImage", "none").lowercase()
        if (includeSnap || snapImage == "marked" || snapImage == "plain") {
            val snap = runSnapshot(
                tab = tab,
                selector = "",
                compact = true,
                imageMode = if (snapImage == "none" && includeSnap) "none" else snapImage,
                format = "jpeg",
                quality = 60,
                maxChars = 10_000,
            )
            snap.optJSONObject("result")?.let { out.put("snapshot", it) }
            if (snap.has("imageBase64")) {
                out.put("imageBase64", snap.getString("imageBase64"))
                    .put("mimeType", snap.getString("mimeType"))
                    .put("width", snap.getInt("width"))
                    .put("height", snap.getInt("height"))
            }
        }
        return out
    }

    private suspend fun debug(groupId: String, args: JSONObject): JSONObject {
        val id = args.optString("tab")
        val tab = authorized(groupId, id) ?: return failure("Tab not found in this group")
        val limit = args.optInt("limit", 30).coerceIn(1, 100)
        return when (args.optString("operation")) {
            "evaluate" -> {
                val script = args.optString("script")
                if (script.isBlank() || script.length > 12_000) return failure("Script is empty or exceeds 12 KB")
                val raw = evaluate(tab, id, script) ?: return failure("Page evaluation unavailable")
                JSONObject().put("result", parseJson(raw, 8000))
            }
            "console" -> {
                val level = args.optString("filter")
                val entries = DevLog.console(id).filter { level.isBlank() || it.level.equals(level, true) }.takeLast(limit)
                val array = JSONArray()
                entries.forEach {
                    array.put(
                        JSONObject()
                            .put("time", it.time)
                            .put("level", it.level)
                            .put("message", it.message.take(1000))
                            .put("source", it.source.take(300)),
                    )
                }
                JSONObject().put("entries", array).put("count", array.length())
            }
            "clear_console" -> {
                DevLog.clearConsole(id)
                JSONObject().put("cleared", true)
            }
            "network" -> {
                val filter = args.optString("filter")
                val timingByUrl = resourceTimingsByUrl(tab)
                val array = JSONArray()
                DevLog.network(id)
                    .filter { filter.isBlank() || it.url.contains(filter, true) || it.type.equals(filter, true) }
                    .takeLast(limit)
                    .forEach { n ->
                        val timing = timingByUrl[n.url]
                        val status = n.status ?: timing?.opt("status")?.takeIf { it != JSONObject.NULL }
                        val item = JSONObject()
                            .put("time", n.time)
                            .put("url", safeUrl(n.url))
                            .put("method", n.method)
                            .put("type", n.type)
                            .put("mainFrame", n.mainFrame)
                            .put("blocked", n.blocked)
                            .put("status", status ?: JSONObject.NULL)
                        if (timing != null) {
                            item.put("durationMs", timing.optInt("durationMs", 0))
                                .put("transferSize", timing.optLong("transferSize", 0))
                                .put("initiator", timing.optString("initiator"))
                        }
                        array.put(item)
                    }
                JSONObject().put("requests", array).put("count", array.length())
            }
            "request" -> {
                val targetUrl = args.optString("requestUrl").trim()
                if (targetUrl.isEmpty()) return failure("requestUrl is required")
                val timingByUrl = resourceTimingsByUrl(tab)
                val hit = DevLog.network(id).lastOrNull { it.url == targetUrl || it.url.contains(targetUrl, true) }
                    ?: return failure("Request not found in captured network log")
                val timing = timingByUrl[hit.url]
                JSONObject()
                    .put("time", hit.time)
                    .put("url", safeUrl(hit.url))
                    .put("method", hit.method)
                    .put("type", hit.type)
                    .put("mainFrame", hit.mainFrame)
                    .put("blocked", hit.blocked)
                    .put("status", hit.status ?: timing?.opt("status") ?: JSONObject.NULL)
                    .put("durationMs", timing?.optInt("durationMs", 0) ?: JSONObject.NULL)
                    .put("transferSize", timing?.optLong("transferSize", 0) ?: JSONObject.NULL)
                    .put("initiator", timing?.optString("initiator") ?: JSONObject.NULL)
            }
            "performance" -> {
                val raw = evaluate(tab, id, BrowserMcpScripts.PERFORMANCE_SCRIPT)
                    ?: return failure("Performance data unavailable")
                JSONObject().put("result", parseJson(raw, 3000))
            }
            else -> failure("Unsupported debug operation")
        }
    }

    private suspend fun resourceTimingsByUrl(tab: BrowserTab): Map<String, JSONObject> {
        val raw = evaluateQuick(tab.id, BrowserMcpScripts.RESOURCE_TIMING_SCRIPT) ?: return emptyMap()
        val arr = runCatching { JSONTokener(raw).nextValue() as? JSONArray }.getOrNull() ?: return emptyMap()
        return buildMap {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url")
                if (url.isNotEmpty()) put(url, obj)
            }
        }
    }

    private suspend fun evaluate(tab: BrowserTab, id: String, script: String): String? {
        val view = withContext(Dispatchers.Main.immediate) { engine.obtain(tab) }
        if (tab.url.startsWith("https://") || tab.url.startsWith("http://")) {
            // obtain() can start a cold WebView navigation. Never evaluate against its transient about:blank page.
            withContext(Dispatchers.Main.immediate) {
                if (view.url.isNullOrBlank() || view.url == "about:blank") engine.load(id, tab.url)
            }
            val ready = withTimeoutOrNull(PAGE_READY_TIMEOUT_MS) {
                var stable = 0
                while (stable < 3) {
                    val state = withContext(Dispatchers.Main.immediate) {
                        val current = engine.peek(id)
                        (current?.url.orEmpty() to engine.isLoading(id))
                    }
                    stable = if (state.first.startsWith("http") && !state.second) stable + 1 else 0
                    delay(200)
                }
                true
            } ?: false
            if (!ready) return null
        }
        return evaluateQuick(id, script)
    }

    private suspend fun evaluateQuick(id: String, script: String): String? = withContext(Dispatchers.Main.immediate) {
        if (engine.peek(id) == null) return@withContext null
        suspendCancellableCoroutine { continuation ->
            engine.evaluate(id, script) { value ->
                if (continuation.isActive) continuation.resume(value)
            }
        }
    }

    private fun parseMarks(arr: JSONArray?): List<BrowserMcpVisualizer.MarkBox> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val r = obj.optJSONObject("rect") ?: continue
                add(
                    BrowserMcpVisualizer.MarkBox(
                        ref = obj.optString("ref"),
                        tag = obj.optString("tag"),
                        role = obj.optString("role"),
                        type = obj.optString("type"),
                        x = r.optDouble("x", 0.0).toFloat(),
                        y = r.optDouble("y", 0.0).toFloat(),
                        w = r.optDouble("w", 0.0).toFloat(),
                        h = r.optDouble("h", 0.0).toFloat(),
                    ),
                )
            }
        }
    }

    private fun parseJsonObject(raw: String): JSONObject =
        runCatching { JSONTokener(raw).nextValue() as? JSONObject }.getOrNull() ?: JSONObject().put("raw", raw.take(4000))

    private fun parseJson(raw: String, maxChars: Int): Any {
        val decoded = try { JSONTokener(raw).nextValue() } catch (_: JSONException) { raw }
        return if (decoded is String) decoded.take(maxChars) else decoded
    }

    private fun safeUrl(value: String): String = runCatching {
        val uri = android.net.Uri.parse(value)
        val builder = uri.buildUpon().clearQuery().fragment(null)
        uri.queryParameterNames
            .filterNot { Regex("token|auth|password|secret|session|code|api.?key|jwt", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            .forEach { key -> uri.getQueryParameters(key).forEach { item -> builder.appendQueryParameter(key, item) } }
        builder.build().toString().take(2048)
    }.getOrDefault(value.substringBefore('?').substringBefore('#').take(2048))

    companion object {
        private const val PAGE_READY_TIMEOUT_MS = 18_000L
    }
}
