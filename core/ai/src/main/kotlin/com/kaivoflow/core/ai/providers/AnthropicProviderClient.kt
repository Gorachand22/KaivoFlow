package com.kaivoflow.core.ai.providers

import com.kaivoflow.core.ai.AnthropicAccumulator
import com.kaivoflow.core.ai.AnthropicWire
import com.kaivoflow.core.ai.ChatRequest
import com.kaivoflow.core.ai.ChatResponse
import com.kaivoflow.core.ai.HttpModelClient
import com.kaivoflow.core.ai.J
import com.kaivoflow.core.ai.ModelConfig
import com.kaivoflow.core.ai.ModelErrors
import com.kaivoflow.core.ai.ReasoningConfig
import com.kaivoflow.core.ai.ReasoningEffort
import com.kaivoflow.core.ai.Role
import com.kaivoflow.core.ai.StreamAccumulator
import com.kaivoflow.core.ai.ToolArguments
import com.kaivoflow.core.ai.ToolCall
import com.kaivoflow.core.ai.ToolChoice
import com.kaivoflow.core.ai.Usage
import com.kaivoflow.core.ai.WireCall
import com.kaivoflow.core.engine.HttpGateway

/**
 * Anthropic Messages API client (Claude 3.5 Sonnet, Claude 3 Opus, Claude 3.7 Sonnet).
 * Supports multimodal image and screenshot vision blocks.
 */
internal class AnthropicProviderClient(
    http: HttpGateway,
    config: ModelConfig,
) : HttpModelClient(http, config) {

    override fun newAccumulator(): StreamAccumulator = AnthropicAccumulator(config.model)

    private fun budgetFor(r: ReasoningConfig?): Int? {
        r ?: return null
        val b = r.budgetTokens ?: when (r.effort) {
            ReasoningEffort.Low -> 1_024
            ReasoningEffort.Medium -> 4_096
            ReasoningEffort.High -> 12_000
            null -> return null
        }
        return b.coerceAtLeast(1_024)
    }

    override fun buildCall(request: ChatRequest, stream: Boolean): WireCall {
        val key = requireKey()
        val headers = buildMap {
            if (key != null) put("x-api-key", key.reveal())
            put("anthropic-version", "2023-06-01")
        }
        val messages = ArrayList<Map<String, Any?>>()
        var pendingResults = ArrayList<Map<String, Any?>>()

        fun flush() {
            if (pendingResults.isNotEmpty()) {
                messages += mapOf("role" to "user", "content" to pendingResults)
                pendingResults = ArrayList()
            }
        }

        for (m in request.messages) {
            when (m.role) {
                Role.Tool -> pendingResults += buildMap {
                    put("type", "tool_result")
                    put("tool_use_id", m.toolCallId)
                    put("content", m.text)
                    if (m.isError) put("is_error", true)
                }
                Role.User -> {
                    flush()
                    if (m.attachments.isEmpty()) {
                        messages += mapOf("role" to "user", "content" to m.text)
                    } else {
                        val blocks = ArrayList<Map<String, Any?>>()
                        for (att in m.attachments) {
                            val base64 = att.base64Data
                            if (base64 != null) {
                                blocks += mapOf(
                                    "type" to "image",
                                    "source" to mapOf(
                                        "type" to "base64",
                                        "media_type" to att.mediaType,
                                        "data" to base64,
                                    ),
                                )
                            }
                        }
                        if (m.text.isNotEmpty()) {
                            blocks += mapOf("type" to "text", "text" to m.text)
                        }
                        messages += mapOf("role" to "user", "content" to blocks)
                    }
                }
                Role.Assistant -> {
                    flush()
                    val blocks = ArrayList<Map<String, Any?>>()
                    (replayable(m.providerData)?.get("anthropic.thinking_blocks") as? List<*>)?.forEach { b ->
                        J.obj(b)?.let { blocks += it }
                    }
                    if (m.text.isNotEmpty()) blocks += mapOf("type" to "text", "text" to m.text)
                    m.toolCalls.forEach {
                        blocks += mapOf(
                            "type" to "tool_use",
                            "id" to it.id,
                            "name" to it.name,
                            "input" to it.arguments,
                        )
                    }
                    messages += mapOf("role" to "assistant", "content" to blocks)
                }
            }
        }
        flush()

        val system = listOfNotNull(
            request.system?.takeIf { it.isNotBlank() },
            if (request.jsonMode) "Reply with a single JSON value and nothing else." else null,
        ).joinToString("\n\n")
        val budget = budgetFor(request.reasoning)

        val body = buildMap<String, Any?> {
            put("model", config.model)
            put("max_tokens", if (budget != null) maxOf(outputCap(request), budget + 1_024) else outputCap(request))
            if (system.isNotEmpty()) put("system", system)
            put("messages", messages)
            if (budget != null) {
                put("thinking", mapOf("type" to "enabled", "budget_tokens" to budget))
            } else if (caps.acceptsTemperature) {
                request.temperature?.let { put("temperature", it.coerceIn(0.0, 1.0)) }
            }
            if (request.tools.isNotEmpty()) {
                put(
                    "tools",
                    request.tools.map {
                        mapOf(
                            "name" to it.name,
                            "description" to it.description,
                            "input_schema" to it.parameters,
                        )
                    },
                )
                when (val c = request.toolChoice) {
                    ToolChoice.Auto -> Unit
                    ToolChoice.None -> put("tool_choice", mapOf("type" to "none"))
                    ToolChoice.Required -> if (budget == null) put("tool_choice", mapOf("type" to "any"))
                    is ToolChoice.Specific -> if (budget == null) put("tool_choice", mapOf("type" to "tool", "name" to c.name))
                }
            }
            if (stream) put("stream", true)
        }

        return WireCall("$base/v1/messages", headers, body)
    }

    override fun parse(json: Map<String, Any?>): ChatResponse {
        if (J.str(json["type"]) == "error") throw ModelErrors.fromStream(J.obj(json["error"]) ?: emptyMap())
        val text = StringBuilder()
        val thinking = StringBuilder()
        val thinkingBlocks = ArrayList<Map<String, Any?>>()
        val calls = ArrayList<ToolCall>()

        J.list(json["content"]).forEachIndexed { i, raw ->
            val b = J.obj(raw) ?: return@forEachIndexed
            when (J.str(b["type"])) {
                "text" -> text.append(J.str(b["text"]).orEmpty())
                "thinking" -> {
                    thinking.append(J.str(b["thinking"]).orEmpty())
                    thinkingBlocks += b
                }
                "redacted_thinking" -> thinkingBlocks += b
                "tool_use" -> {
                    val name = J.str(b["name"]) ?: return@forEachIndexed
                    val p = ToolArguments.fromProvider(b["input"])
                    calls += ToolCall(J.str(b["id"]) ?: "call_$i", name, p.arguments, p.error, p.raw)
                }
            }
        }
        val usage = J.obj(json["usage"])?.let { AnthropicWire.usage(it) } ?: Usage()
        return ChatResponse(
            text = text.toString(),
            toolCalls = calls,
            usage = usage,
            finish = AnthropicWire.finish(J.str(json["stop_reason"]), calls.isNotEmpty()),
            thinking = thinking.toString(),
            providerData = AnthropicWire.messageData(thinkingBlocks, config.model),
            model = J.str(json["model"]),
        )
    }
}
