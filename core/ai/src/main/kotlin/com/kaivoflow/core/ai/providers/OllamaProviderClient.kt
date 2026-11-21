package com.kaivoflow.core.ai.providers

import com.kaivoflow.core.ai.ChatRequest
import com.kaivoflow.core.ai.ChatResponse
import com.kaivoflow.core.ai.FinishReason
import com.kaivoflow.core.ai.HttpModelClient
import com.kaivoflow.core.ai.J
import com.kaivoflow.core.ai.ModelConfig
import com.kaivoflow.core.ai.OllamaAccumulator
import com.kaivoflow.core.ai.Role
import com.kaivoflow.core.ai.StreamAccumulator
import com.kaivoflow.core.ai.ToolArguments
import com.kaivoflow.core.ai.ToolCall
import com.kaivoflow.core.ai.Usage
import com.kaivoflow.core.ai.WireCall
import com.kaivoflow.core.engine.HttpGateway

/**
 * Ollama on-device / local network model client.
 * Uses newline-delimited JSON (ndjson) streaming.
 * Supports multimodal local vision models (Llama 3.2 Vision, Moondream, Bakllava).
 */
internal class OllamaProviderClient(
    http: HttpGateway,
    config: ModelConfig,
) : HttpModelClient(http, config) {

    override val ndjson: Boolean = true
    override fun newAccumulator(): StreamAccumulator = OllamaAccumulator(config.model)

    override fun buildCall(request: ChatRequest, stream: Boolean): WireCall {
        val key = requireKey()
        val headers = if (key != null) mapOf("Authorization" to "Bearer ${key.reveal()}") else emptyMap()
        val messages = ArrayList<Map<String, Any?>>()

        request.system?.takeIf { it.isNotBlank() }?.let {
            messages += mapOf("role" to "system", "content" to it)
        }

        for (m in request.messages) {
            messages += when (m.role) {
                Role.User -> buildMap {
                    put("role", "user")
                    put("content", m.text)
                    val images = m.attachments.filter { it.isImage }.mapNotNull { it.base64Data }
                    if (images.isNotEmpty()) {
                        put("images", images)
                    }
                }
                Role.Tool -> buildMap {
                    put("role", "tool")
                    put("content", m.text)
                    m.toolName?.let { put("tool_name", it) }
                }
                Role.Assistant -> buildMap {
                    put("role", "assistant")
                    put("content", m.text)
                    if (m.toolCalls.isNotEmpty()) {
                        put(
                            "tool_calls",
                            m.toolCalls.map {
                                mapOf("function" to mapOf("name" to it.name, "arguments" to it.arguments))
                            },
                        )
                        (replayable(m.providerData)?.get("ollama.thinking") as? String)?.let {
                            put("thinking", it)
                        }
                    }
                }
            }
        }

        val body = buildMap<String, Any?> {
            put("model", config.model)
            put("messages", messages)
            put("stream", stream)
            put(
                "options",
                buildMap<String, Any?> {
                    request.temperature?.let { put("temperature", it) }
                    put("num_predict", outputCap(request))
                },
            )
            if (request.tools.isNotEmpty()) {
                put(
                    "tools",
                    request.tools.map {
                        mapOf(
                            "type" to "function",
                            "function" to mapOf("name" to it.name, "description" to it.description, "parameters" to it.parameters),
                        )
                    },
                )
            } else if (request.jsonMode) {
                put("format", "json")
            }
            request.reasoning?.let { put("think", true) }
        }

        return WireCall("${base.removeSuffix("/v1")}/api/chat", headers, body)
    }

    override fun parse(json: Map<String, Any?>): ChatResponse {
        val msg = J.obj(json["message"]) ?: emptyMap()
        val text = J.str(msg["content"]).orEmpty()
        val thinking = J.str(msg["thinking"]).orEmpty()
        val calls = J.list(msg["tool_calls"]).mapIndexedNotNull { i, raw ->
            val c = J.obj(raw) ?: return@mapIndexedNotNull null
            val fn = J.obj(c["function"]) ?: return@mapIndexedNotNull null
            val name = J.str(fn["name"]) ?: return@mapIndexedNotNull null
            val p = ToolArguments.fromProvider(fn["arguments"])
            ToolCall(J.str(c["id"]) ?: "call_$i", name, p.arguments, p.error, p.raw)
        }
        val usage = Usage(
            promptTokens = J.long(json["prompt_eval_count"]),
            completionTokens = J.long(json["eval_count"]),
        )
        val finish = when {
            calls.isNotEmpty() -> FinishReason.ToolCalls
            J.str(json["done_reason"]) == "length" -> FinishReason.Length
            (json["done"] as? Boolean) == true -> FinishReason.Stop
            else -> FinishReason.Other
        }
        val data = if (thinking.isNotEmpty()) mapOf("ollama.thinking" to thinking, "_model" to config.model) else null
        return ChatResponse(
            text = text,
            toolCalls = calls,
            usage = usage,
            finish = finish,
            thinking = thinking,
            providerData = data,
            model = J.str(json["model"]),
        )
    }
}
