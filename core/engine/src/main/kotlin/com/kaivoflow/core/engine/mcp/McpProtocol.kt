package com.kaivoflow.core.engine.mcp

import com.kaivoflow.core.model.ParamJson

/** A workflow the person chose to make available to MCP clients. */
data class McpWorkflow(
    val id: String,
    val name: String,
    val description: String,
    val trigger: String,
    val steps: List<String>,
)

/** What one execution returned to the MCP client. */
data class McpRunResult(
    val status: String,
    val runId: String?,
    val output: List<Map<String, Any?>>,
    val error: String?,
    val durationMs: Long?,
)

/**
 * What the MCP server may do in the app. The app binds it to its repositories and engine; it only ever sees workflows the
 * person switched on for MCP, so a client can never find or run anything else.
 */
interface McpHost {
    suspend fun workflows(): List<McpWorkflow>
    suspend fun execute(workflowId: String, inputs: Map<String, Any?>): McpRunResult
}

/**
 * The Model Context Protocol, the part KaivoFlow serves: JSON-RPC 2.0 messages over HTTP POST (the "Streamable HTTP"
 * transport, answered with plain JSON). It offers the same three tools as n8n's instance-level MCP server:
 *  - `search_workflows` lists the workflows the person made available (optionally filtered by words),
 *  - `get_workflow_details` describes one of them: what starts it and its Steps,
 *  - `execute_workflow` runs one with the inputs the client gives, and returns its result.
 *
 * Pure: no sockets, no Android. Every answer is a JSON-RPC object; notifications get no answer (the transport replies 202).
 */
class McpProtocol(
    private val host: McpHost,
    private val serverVersion: String = "1.0.0",
) {
    /** Handles one request body. Returns the JSON text to send back, or null for a notification. */
    suspend fun handle(body: String): String? {
        val parsed = ParamJson.parse(body)
        val root = (parsed as? ParamJson.Parsed.Ok)?.value
            ?: return error(null, PARSE_ERROR, "The request is not valid JSON.")
        // A batch: answer each request in it, skip notifications.
        if (root is List<*>) {
            val answers = root.mapNotNull { m -> (m as? Map<*, *>)?.let { handleOne(it) } }
            return if (answers.isEmpty()) null else "[" + answers.joinToString(",") + "]"
        }
        val msg = root as? Map<*, *> ?: return error(null, INVALID_REQUEST, "The request must be a JSON object.")
        return handleOne(msg)
    }

    private suspend fun handleOne(msg: Map<*, *>): String? {
        val id = msg["id"]
        val method = msg["method"]?.toString() ?: return error(id, INVALID_REQUEST, "The request has no method.")
        val isNotification = !msg.containsKey("id")
        if (msg["jsonrpc"] != "2.0") return if (isNotification) null else error(id, INVALID_REQUEST, "Only JSON-RPC 2.0 is supported.")
        val params = (msg["params"] as? Map<*, *>).orEmpty()
        if (isNotification) return null
        return try {
            when (method) {
                "initialize" -> result(id, initialize(params))
                "ping" -> result(id, emptyMap<String, Any?>())
                "tools/list" -> result(id, mapOf("tools" to TOOLS))
                "tools/call" -> result(id, callTool(params))
                "resources/list" -> result(id, mapOf("resources" to emptyList<Any>()))
                "prompts/list" -> result(id, mapOf("prompts" to emptyList<Any>()))
                else -> error(id, METHOD_NOT_FOUND, "Unknown method \"${method.take(60)}\".")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error(id, INTERNAL_ERROR, "The server could not complete the request.")
        }
    }

    private fun initialize(params: Map<*, *>): Map<String, Any?> {
        val asked = params["protocolVersion"]?.toString()
        return mapOf(
            "protocolVersion" to (asked?.takeIf { it in SUPPORTED_VERSIONS } ?: SUPPORTED_VERSIONS.first()),
            "capabilities" to mapOf("tools" to mapOf("listChanged" to false)),
            "serverInfo" to mapOf("name" to "KaivoFlow", "title" to "KaivoFlow workflows", "version" to serverVersion),
            "instructions" to "KaivoFlow runs automations on the person's Android phone. Use search_workflows to see the workflows " +
                "they made available, get_workflow_details to learn what one needs, and execute_workflow to run it. " +
                "Only workflows the person switched on for MCP exist here.",
        )
    }

    private suspend fun callTool(params: Map<*, *>): Map<String, Any?> {
        val name = params["name"]?.toString().orEmpty()
        val args = (params["arguments"] as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value }
        return when (name) {
            "search_workflows" -> {
                val query = args["query"]?.toString()?.trim().orEmpty().lowercase()
                val limit = (args["limit"] as? Number)?.toInt()?.coerceIn(1, 100) ?: 50
                val all = host.workflows()
                val hits = if (query.isEmpty()) all else all.filter { w ->
                    query.split(Regex("\\s+")).all { q -> w.name.lowercase().contains(q) || w.description.lowercase().contains(q) }
                }
                text(mapOf("count" to hits.size, "workflows" to hits.take(limit).map { summary(it) }))
            }
            "get_workflow_details" -> {
                val w = find(args["workflowId"]) ?: return notFound(args["workflowId"])
                text(summary(w) + mapOf("steps" to w.steps, "howToRun" to "Call execute_workflow with workflowId and an inputs object; the inputs become the first item the workflow receives."))
            }
            "execute_workflow" -> {
                val w = find(args["workflowId"]) ?: return notFound(args["workflowId"])
                val inputs = (args["inputs"] as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value }
                val r = host.execute(w.id, inputs)
                val ok = r.status.equals("Succeeded", true) || r.status.equals("PartialSuccess", true)
                text(
                    buildMap {
                        put("workflowId", w.id)
                        put("status", r.status)
                        r.runId?.let { put("runId", it) }
                        r.durationMs?.let { put("durationMs", it) }
                        put("output", r.output)
                        r.error?.let { put("error", it) }
                    },
                    isError = !ok,
                )
            }
            else -> text(mapOf("error" to "Unknown tool \"${name.take(60)}\". Tools: search_workflows, get_workflow_details, execute_workflow."), isError = true)
        }
    }

    private suspend fun find(id: Any?): McpWorkflow? {
        val wanted = id?.toString()?.trim().orEmpty()
        if (wanted.isEmpty()) return null
        return host.workflows().firstOrNull { it.id == wanted }
    }

    private fun notFound(id: Any?) = text(
        mapOf("error" to "No available workflow has the id \"${id?.toString().orEmpty().take(80)}\". Call search_workflows to see the ones you may use."),
        isError = true,
    )

    private fun summary(w: McpWorkflow) = mapOf("id" to w.id, "name" to w.name, "description" to w.description, "trigger" to w.trigger)

    private fun text(value: Any?, isError: Boolean = false): Map<String, Any?> =
        mapOf("content" to listOf(mapOf("type" to "text", "text" to ParamJson.write(value))), "isError" to isError)

    private fun result(id: Any?, value: Any?): String = ParamJson.write(mapOf("jsonrpc" to "2.0", "id" to id, "result" to value))

    private fun error(id: Any?, code: Int, message: String): String =
        ParamJson.write(mapOf("jsonrpc" to "2.0", "id" to id, "error" to mapOf("code" to code, "message" to message)))

    companion object {
        val SUPPORTED_VERSIONS = listOf("2025-06-18", "2025-03-26", "2024-11-05")
        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INTERNAL_ERROR = -32603

        private fun obj(props: Map<String, Any?>, required: List<String> = emptyList()) =
            mapOf("type" to "object", "properties" to props, "required" to required)

        val TOOLS: List<Map<String, Any?>> = listOf(
            mapOf(
                "name" to "search_workflows",
                "description" to "Lists the KaivoFlow workflows the person made available to MCP, with id, name, description and trigger.",
                "inputSchema" to obj(mapOf(
                    "query" to mapOf("type" to "string", "description" to "Words to filter by name or description"),
                    "limit" to mapOf("type" to "integer", "description" to "At most this many (default 50)"),
                )),
            ),
            mapOf(
                "name" to "get_workflow_details",
                "description" to "Describes one available workflow: what starts it and the Steps it runs.",
                "inputSchema" to obj(mapOf("workflowId" to mapOf("type" to "string")), listOf("workflowId")),
            ),
            mapOf(
                "name" to "execute_workflow",
                "description" to "Runs one available workflow on the phone and returns its status and output. inputs become the first item it receives.",
                "inputSchema" to obj(mapOf(
                    "workflowId" to mapOf("type" to "string"),
                    "inputs" to mapOf("type" to "object", "description" to "Data for the workflow, e.g. {\"message\": \"hi\"}"),
                ), listOf("workflowId")),
            ),
        )
    }
}
