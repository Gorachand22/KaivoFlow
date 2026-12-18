package com.kaivoflow.feature.browser.mcp

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Group-scoped Browser MCP surface for KaivoFlow's own Android WebViews.
 *
 * This is an original Android implementation inspired by the capabilities and interaction
 * patterns of browser automation protocols. It deliberately does not depend on Chrome's CDP or Puppeteer.
 */
fun interface BrowserMcpHost {
    suspend fun execute(groupId: String, tool: String, arguments: JSONObject): JSONObject
}

class BrowserMcpProtocol(
    private val host: BrowserMcpHost,
    private val enabledGroups: () -> Set<String>,
    private val groupSummaries: () -> JSONArray,
    private val permissionMode: () -> BrowserMcpPermissionMode = { BrowserMcpPermissionMode.ASK },
    private val version: String = "0.1.0",
) {
    suspend fun handle(body: String): String? {
        val message = try { JSONTokener(body).nextValue() } catch (_: JSONException) {
            return error(JSONObject.NULL, -32700, "Parse error")
        }
        if (message is JSONArray) {
            if (message.length() == 0) return error(JSONObject.NULL, -32600, "Invalid request")
            val responses = JSONArray()
            for (index in 0 until message.length()) {
                val item = message.optJSONObject(index)
                val response = if (item == null) error(JSONObject.NULL, -32600, "Invalid request")
                    else handleRequest(item)
                if (response != null) responses.put(JSONTokener(response).nextValue())
            }
            return if (responses.length() == 0) null else responses.toString()
        }
        val root = message as? JSONObject ?: return error(JSONObject.NULL, -32600, "Invalid request")
        return handleRequest(root)
    }

    private suspend fun handleRequest(root: JSONObject): String? {
        val id = root.opt("id")
        val method = root.optString("method")
        if (method.isBlank()) return error(id, -32600, "Invalid request")
        if (root.optString("jsonrpc") != "2.0") return error(id, -32600, "Only JSON-RPC 2.0 is supported")
        if (!root.has("id")) return null
        val params = root.optJSONObject("params") ?: JSONObject()
        return try {
            val result = when (method) {
                "initialize" -> initialize(params)
                "ping" -> JSONObject()
                "tools/list" -> JSONObject().put("tools", tools())
                "tools/call" -> call(params)
                "resources/list" -> JSONObject().put("resources", JSONArray())
                "prompts/list" -> JSONObject().put("prompts", JSONArray())
                else -> return error(id, -32601, "Method not found")
            }
            JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error(id, -32603, "Browser MCP request failed")
        }
    }

    private fun initialize(params: JSONObject) = JSONObject()
        .put("protocolVersion", params.optString("protocolVersion").takeIf { it in SUPPORTED_VERSIONS } ?: SUPPORTED_VERSIONS.first())
        .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
        .put("serverInfo", JSONObject().put("name", "kaivoflow-browser-mcp").put("title", "KaivoFlow Browser MCP").put("version", version))
        .put("instructions", "This connection uses one universal BrowserMCP credential. First call groups to list enabled browser groups, and pass groupId on every other call. Tips for fast 1-turn execution: (1) use browser operation='batch' to inspect/reload/evaluate across all tabs in a group concurrently; (2) use inspect operation='snapshot' with image='marked' for Set-of-Marks colored numbered screenshots + low-token compact tree; (3) interact accepts find:Name / css:selector directly, verifies fill/type values, supports wait steps, and returns updated snapshot via includeSnapshot=true.")

    private suspend fun call(params: JSONObject): JSONObject {
        val name = params.optString("name")
        val args = params.optJSONObject("arguments") ?: JSONObject()
        if (name !in TOOL_NAMES) return toolResult(JSONObject().put("error", "Unknown tool").put("available", JSONArray(TOOL_NAMES)), true)
        if (name == "groups") {
            return toolResult(JSONObject().put("groups", groupSummaries()).put("count", groupSummaries().length()))
        }
        val groupId = args.optString("groupId").takeIf { it.isNotBlank() }
            ?: return toolResult(JSONObject().put("error", "groupId is required. Call groups first."), true)
        if (groupId !in enabledGroups()) {
            return toolResult(JSONObject().put("error", "This group is not enabled for Browser MCP or access has been revoked."), true)
        }
        val mode = permissionMode()
        if (mode == BrowserMcpPermissionMode.READ_ONLY && isMutatingCall(name, args)) {
            return toolResult(JSONObject().put("error", "Blocked by BrowserMCP Read-only mode."), true)
        }
        if (mode == BrowserMcpPermissionMode.STRICT && isStrictBlockedCall(name, args)) {
            return toolResult(JSONObject().put("error", "Blocked by BrowserMCP Strict mode."), true)
        }
        return try {
            toolResult(host.execute(groupId, name, args))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            toolResult(JSONObject().put("error", "Operation failed"), true)
        }
    }

    private fun isMutatingCall(tool: String, args: JSONObject): Boolean = when (tool) {
        "interact" -> true
        "browser" -> {
            val op = args.optString("operation")
            op in setOf("open", "close", "select", "navigate", "reload", "back", "forward", "stop") ||
                (op == "batch" && args.optString("action") in setOf("reload", "navigate"))
        }
        "configure" -> args.optString("operation") != "get"
        else -> false
    }

    private fun isStrictBlockedCall(tool: String, args: JSONObject): Boolean = when (tool) {
        "debug" -> args.optString("operation") in setOf("evaluate", "cookies")
        "browser" -> args.optString("operation") == "batch" && args.optString("action") == "evaluate"
        else -> false
    }

    private fun tools() = JSONArray().apply {
        addTool(this, "groups",
            "List browser groups explicitly enabled for Browser MCP. Call this first and use the returned groupId in every other tool.",
            obj("operation" to str("list")), listOf("operation"))
        addTool(this, "browser",
            "Manage tabs in the selected group or run parallel group-wide batch operations: list, open, close, select, navigate, reload, back, forward, stop, wait (supports selector/text), and batch (run snapshot/page/reload/navigate/evaluate/wait across all or selected tabs in 1 turn).",
            obj(
                "groupId" to str("Group ID returned by groups"),
                "operation" to str("list|open|close|select|navigate|reload|back|forward|stop|wait|batch"),
                "tab" to str("Group-local tab id; required except list/open/batch"),
                "tabs" to JSONObject().put("type", "array").put("items", str("Optional tab IDs for batch; omit to target all tabs in group")),
                "action" to str("For batch: snapshot|page|reload|navigate|evaluate|wait"),
                "select" to bool("For open: immediately focus the opened tab"),
                "compact" to bool("For batch snapshot: return token-saving compact tree (default true)"),
                "script" to str("For batch evaluate: JS expression"),
                "selector" to str("For wait/batch wait: CSS selector to wait for"),
                "text" to str("For wait/batch wait: visible text to wait for"),
                "url" to str("Destination URL for open, navigate, or batch navigate"),
                "waitUntil" to str("none|commit|domcontentloaded|load|network_idle"),
                "timeoutMs" to integer("Wait timeout, capped by server"),
            ), listOf("groupId", "operation"))
        addTool(this, "inspect",
            "Inspect a group tab with low-token compact trees or Set-of-Marks colored numbered screenshots (image='marked' or screenshot marked=true). Scans visible DOM, shadow DOM, and same-origin iframes.",
            obj(
                "groupId" to str("Group ID returned by groups"),
                "operation" to str("snapshot|screenshot|element|css|page|html"),
                "tab" to str("Group-local tab id"),
                "compact" to bool("For snapshot: omit verbose JSON fields and return compact tree lines (default true)"),
                "image" to str("For snapshot: none|marked|plain (marked draws colored eN boxes like Human-Touch)"),
                "marked" to bool("For screenshot: draw Set-of-Marks colored eN boxes on interactive targets"),
                "ref" to str("Element ref returned by snapshot (also crops screenshot if given)"),
                "selector" to str("Optional CSS selector for scoped inspection"),
                "format" to str("png|jpeg|webp"),
                "quality" to integer("Image quality 1-100 for jpeg/webp"),
                "maxChars" to integer("Text output cap"),
            ), listOf("groupId", "operation", "tab"))
        addTool(this, "interact",
            "Perform up to 16 ordered actions in 1 turn with verified form read-back and optional post-action snapshot. Targets accept eN refs, find:Name, find:role:Name, or css:selector.",
            obj(
                "groupId" to str("Group ID returned by groups"),
                "tab" to str("Group-local tab id"),
                "operations" to JSONObject().put("type", "array").put("items", JSONObject().put("type", "object").put("properties", JSONObject()
                    .put("op", str("click|fill|type|select_option|hover|scroll_into_view|key|scroll|wait"))
                    .put("target", str("eN ref, find:Name, find:role:Name, or css:selector (optional for scroll/wait)"))
                    .put("value", str("Value for fill, type, or select_option"))
                    .put("key", str("Key for key action (e.g. Enter, Tab, Escape)"))
                    .put("ms", integer("Delay in ms for wait step"))
                    .put("selector", str("CSS selector for wait step"))
                    .put("text", str("Visible text for wait step"))
                    .put("timeoutMs", integer("Max wait for wait step"))
                    .put("deltaX", integer("Horizontal scroll amount"))
                    .put("deltaY", integer("Vertical scroll amount")))
                    .put("required", JSONArray(listOf("op")))),
                "waitAfter" to str("none|dom|network_idle"),
                "includeSnapshot" to bool("Return a compact snapshot after actions"),
                "snapshotImage" to str("none|marked|plain (return image alongside post-action snapshot)"),
            ), listOf("groupId", "tab", "operations"))
        addTool(this, "debug",
            "Debug one group tab: evaluate page JS, read/clear console, inspect network requests + timings/status, inspect a specific requestUrl, or read performance metrics.",
            obj(
                "groupId" to str("Group ID returned by groups"),
                "operation" to str("evaluate|console|clear_console|network|request|performance"),
                "tab" to str("Group-local tab id"),
                "script" to str("JavaScript expression or function body"),
                "limit" to integer("Maximum records to return"),
                "filter" to str("Optional console level or network URL/type filter"),
                "requestUrl" to str("URL or substring for operation='request'"),
            ), listOf("groupId", "operation", "tab"))
        addTool(this, "configure",
            "Read the current viewport and page configuration for a group tab.",
            obj(
                "groupId" to str("Group ID returned by groups"),
                "operation" to str("get"),
                "tab" to str("Group-local tab id"),
            ), listOf("groupId", "operation", "tab"))
    }

    private fun addTool(
        target: JSONArray,
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>,
    ) {
        target.put(JSONObject()
            .put("name", name)
            .put("description", description)
            .put("inputSchema", JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray(required))))
    }

    private fun obj(vararg fields: Pair<String, JSONObject>) = JSONObject().apply {
        fields.forEach { (key, value) -> put(key, value) }
    }

    private fun str(description: String) = JSONObject().put("type", "string").put("description", description)
    private fun integer(description: String) = JSONObject().put("type", "integer").put("description", description)
    private fun number(description: String) = JSONObject().put("type", "number").put("description", description)
    private fun bool(description: String) = JSONObject().put("type", "boolean").put("description", description)

    private fun toolResult(value: JSONObject, isError: Boolean = value.has("error")): JSONObject {
        val imageData = value.optString("imageBase64").takeIf { it.isNotBlank() }
        val structured = JSONObject(value.toString()).apply { remove("imageBase64") }
        val content = JSONArray()
        if (imageData != null) {
            content.put(JSONObject().put("type", "image").put("data", imageData)
                .put("mimeType", value.optString("mimeType", "image/jpeg")))
            val textSummary = if (structured.has("result") || structured.has("snapshot")) {
                structured.toString()
            } else {
                "Screenshot: " + value.optInt("width") + "x" + value.optInt("height")
            }
            content.put(JSONObject().put("type", "text").put("text", textSummary))
        } else {
            content.put(JSONObject().put("type", "text").put("text", value.toString()))
        }
        return JSONObject().put("content", content).put("structuredContent", structured).put("isError", isError)
    }

    private fun error(id: Any?, code: Int, message: String): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("error", JSONObject().put("code", code).put("message", message)).toString()

    companion object {
        private val TOOL_NAMES = setOf("groups", "browser", "inspect", "interact", "debug", "configure")
        private val SUPPORTED_VERSIONS = listOf("2025-06-18", "2025-03-26", "2024-11-05")
    }
}

