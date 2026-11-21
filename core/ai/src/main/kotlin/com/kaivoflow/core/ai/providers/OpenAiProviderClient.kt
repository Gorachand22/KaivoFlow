package com.kaivoflow.core.ai.providers

import com.kaivoflow.core.ai.ChatRequest
import com.kaivoflow.core.ai.ChatResponse
import com.kaivoflow.core.ai.FinishReason
import com.kaivoflow.core.ai.HttpModelClient
import com.kaivoflow.core.ai.J
import com.kaivoflow.core.ai.ModelConfig
import com.kaivoflow.core.ai.ModelErrorKind
import com.kaivoflow.core.ai.ModelErrors
import com.kaivoflow.core.ai.ModelException
import com.kaivoflow.core.ai.OpenAiAccumulator
import com.kaivoflow.core.ai.OpenAiWire
import com.kaivoflow.core.ai.Role
import com.kaivoflow.core.ai.StreamAccumulator
import com.kaivoflow.core.ai.TokenParam
import com.kaivoflow.core.ai.ToolArguments
import com.kaivoflow.core.ai.ToolCall
import com.kaivoflow.core.ai.ToolChoice
import com.kaivoflow.core.ai.Usage
import com.kaivoflow.core.ai.WireCall
import com.kaivoflow.core.engine.HttpGateway

/**
 * OpenAI Chat Completions provider client.
 * Also powers compatible providers (Groq, OpenRouter, DeepSeek, Mistral, Together, vLLM).
 * Supports multimodal image and screenshot attachments.
 */
internal class OpenAiProviderClient(
    http: HttpGateway,
    config: ModelConfig,
) : HttpModelClient(http, config) {

    override fun newAccumulator(): StreamAccumulator = OpenAiAccumulator(config.model)

    override fun buildCall(request: ChatRequest, stream: Boolean): WireCall {
        val key = requireKey()
        val headers = if (key != null) mapOf("Authorization" to "Bearer ${key.reveal()}") else emptyMap()
        val messages = ArrayList<Map<String, Any?>>()

        request.system?.takeIf { it.isNotBlank() }?.let {
            messages += mapOf("role" to "system", "content" to it)
        }

        for (m in request.messages) {
            messages += when (m.role) {
                Role.User -> {
                    if (m.attachments.isEmpty()) {
                        mapOf("role" to "user", "content" to m.text)
                    } else {
                        val contentList = mutableListOf<Map<String, Any?>>()
                        if (m.text.isNotBlank()) {
                            contentList += mapOf("type" to "text", "text" to m.text)
                        }
                        for (att in m.attachments) {
                            val base64 = att.base64Data
                            if (base64 != null) {
                                contentList += mapOf(
                                    "type" to "image_url",
                                    "image_url" to mapOf(
                                        "url" to "data:${att.mediaType};base64,$base64",
                                    ),
                                )
                            }
                        }
                        mapOf("role" to "user", "content" to contentList)
                    }
                }
                Role.Tool -> mapOf("role" to "tool", "tool_call_id" to m.toolCallId, "content" to m.text)
                Role.Assistant -> buildMap {
                    put("role", "assistant")
                    put("content", m.text.ifEmpty { null })
                    if (m.toolCalls.isNotEmpty()) {
                        put(
                            "tool_calls",
                            m.toolCalls.map {
                                mapOf(
                                    "id" to it.id,
                                    "type" to "function",
                                    "function" to mapOf("name" to it.name, "arguments" to J.write(it.arguments)),
                                )
                            },
                        )
                        (replayable(m.providerData)?.get("openai.reasoning_content") as? String)?.let {
                            put("reasoning_content", it)
                        }
                    }
                }
            }
        }

        val body = buildMap<String, Any?> {
            put("model", config.model)
            put("messages", messages)
            if (caps.acceptsTemperature) request.temperature?.let { put("temperature", it) }
            put(
                if (caps.tokenParam == TokenParam.MaxCompletionTokens) "max_completion_tokens" else "max_tokens",
                outputCap(request),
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
                if (caps.acceptsToolChoice) {
                    when (val c = request.toolChoice) {
                        ToolChoice.Auto -> Unit
                        ToolChoice.Required -> put("tool_choice", "required")
                        ToolChoice.None -> put("tool_choice", "none")
                        is ToolChoice.Specific -> put("tool_choice", mapOf("type" to "function", "function" to mapOf("name" to c.name)))
                    }
                }
            }
            if (request.jsonMode && request.tools.isEmpty()) put("response_format", mapOf("type" to "json_object"))
            val effort = request.reasoning?.effort
            if (effort != null && caps.acceptsReasoningEffort) put("reasoning_effort", effort.name.lowercase())
            if (stream) {
                put("stream", true)
                put("stream_options", mapOf("include_usage" to true))
            }
        }

        return WireCall("$base/chat/completions", headers, body)
    }

    override fun parse(json: Map<String, Any?>): ChatResponse {
        J.obj(json["error"])?.let { throw ModelErrors.fromStream(it) }
        val choice = J.obj(J.list(json["choices"]).firstOrNull())
            ?: throw ModelException(ModelErrorKind.Malformed, "The provider reply has no choices.")
        val msg = J.obj(choice["message"]) ?: emptyMap()
        val text = J.str(msg["content"]).orEmpty()
        val thinking = (J.str(msg["reasoning_content"]) ?: J.str(msg["reasoning"])).orEmpty()
        val calls = J.list(msg["tool_calls"]).mapIndexedNotNull { i, raw ->
            val c = J.obj(raw) ?: return@mapIndexedNotNull null
            val fn = J.obj(c["function"]) ?: return@mapIndexedNotNull null
            val name = J.str(fn["name"]) ?: return@mapIndexedNotNull null
            val p = ToolArguments.fromProvider(fn["arguments"])
            ToolCall(J.str(c["id"]) ?: "call_$i", name, p.arguments, p.error, p.raw)
        }
        val usage = J.obj(json["usage"])?.let { OpenAiWire.usage(it) } ?: Usage()
        val finish = when (J.str(choice["finish_reason"])) {
            "tool_calls", "function_call" -> FinishReason.ToolCalls
            "stop" -> FinishReason.Stop
            "length" -> FinishReason.Length
            else -> if (calls.isNotEmpty()) FinishReason.ToolCalls else FinishReason.Other
        }
        return ChatResponse(
            text = text,
            toolCalls = calls,
            usage = usage,
            finish = finish,
            thinking = thinking,
            providerData = OpenAiWire.messageData(thinking, calls.isNotEmpty(), config.model),
            model = J.str(json["model"]),
        )
    }
}
