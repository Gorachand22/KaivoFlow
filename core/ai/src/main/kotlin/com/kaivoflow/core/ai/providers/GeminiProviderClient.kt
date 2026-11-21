package com.kaivoflow.core.ai.providers

import com.kaivoflow.core.ai.ChatRequest
import com.kaivoflow.core.ai.ChatResponse
import com.kaivoflow.core.ai.GeminiAccumulator
import com.kaivoflow.core.ai.HttpModelClient
import com.kaivoflow.core.ai.J
import com.kaivoflow.core.ai.ModelConfig
import com.kaivoflow.core.ai.ModelErrorKind
import com.kaivoflow.core.ai.ModelException
import com.kaivoflow.core.ai.ModelErrors
import com.kaivoflow.core.ai.ReasoningEffort
import com.kaivoflow.core.ai.Role
import com.kaivoflow.core.ai.StreamAccumulator
import com.kaivoflow.core.ai.StreamEvent
import com.kaivoflow.core.ai.ToolChoice
import com.kaivoflow.core.ai.WireCall
import com.kaivoflow.core.engine.HttpGateway

private val GEMINI_MODEL_RE = Regex("^[a-zA-Z0-9_.:-]+$")

/**
 * Google Gemini provider client (Gemini 2.5 Flash, 2.5 Pro, 2.0 Flash).
 * Supports multimodal inlineData images, thought signatures, and function declarations.
 */
internal class GeminiProviderClient(
    http: HttpGateway,
    config: ModelConfig,
) : HttpModelClient(http, config) {

    init {
        if (!GEMINI_MODEL_RE.matches(config.model)) {
            throw ModelException(ModelErrorKind.BadRequest, "The model name has characters that are not allowed.")
        }
    }

    override fun newAccumulator(): StreamAccumulator = GeminiAccumulator(config.model)

    override fun buildCall(request: ChatRequest, stream: Boolean): WireCall {
        val key = requireKey()
        val headers = if (key != null) mapOf("x-goog-api-key" to key.reveal()) else emptyMap()
        val contents = ArrayList<Map<String, Any?>>()
        var pending = ArrayList<Map<String, Any?>>()

        fun flush() {
            if (pending.isNotEmpty()) {
                contents += mapOf("role" to "user", "parts" to pending)
                pending = ArrayList()
            }
        }

        for (m in request.messages) {
            when (m.role) {
                Role.Tool -> pending += mapOf(
                    "functionResponse" to mapOf(
                        "name" to (m.toolName ?: "tool"),
                        "response" to mapOf("result" to m.text),
                    ),
                )
                Role.User -> {
                    flush()
                    val parts = ArrayList<Map<String, Any?>>()
                    for (att in m.attachments) {
                        val base64 = att.base64Data
                        if (base64 != null) {
                            parts += mapOf(
                                "inlineData" to mapOf(
                                    "mimeType" to att.mediaType,
                                    "data" to base64,
                                ),
                            )
                        }
                    }
                    if (m.text.isNotEmpty() || parts.isEmpty()) {
                        parts += mapOf("text" to m.text)
                    }
                    contents += mapOf("role" to "user", "parts" to parts)
                }
                Role.Assistant -> {
                    flush()
                    val parts = ArrayList<Map<String, Any?>>()
                    if (m.text.isNotEmpty()) {
                        val sig = replayable(m.providerData)?.get("gemini.textSignature") as? String
                        parts += buildMap {
                            put("text", m.text)
                            if (sig != null) put("thoughtSignature", sig)
                        }
                    }
                    m.toolCalls.forEach {
                        val sig = replayable(it.providerData)?.get("gemini.thoughtSignature") as? String
                        parts += buildMap {
                            put("functionCall", mapOf("name" to it.name, "args" to it.arguments))
                            if (sig != null) put("thoughtSignature", sig)
                        }
                    }
                    contents += mapOf("role" to "model", "parts" to parts)
                }
            }
        }
        flush()

        val body = buildMap<String, Any?> {
            request.system?.takeIf { it.isNotBlank() }?.let {
                put("systemInstruction", mapOf("parts" to listOf(mapOf("text" to it))))
            }
            put("contents", contents)
            if (request.tools.isNotEmpty()) {
                put(
                    "tools",
                    listOf(
                        mapOf(
                            "functionDeclarations" to request.tools.map {
                                mapOf(
                                    "name" to it.name,
                                    "description" to it.description,
                                    "parameters" to stripUnsupported(it.parameters),
                                )
                            },
                        ),
                    ),
                )
                val cfg: Map<String, Any?>? = when (val c = request.toolChoice) {
                    ToolChoice.Auto -> null
                    ToolChoice.Required -> mapOf("mode" to "ANY")
                    ToolChoice.None -> mapOf("mode" to "NONE")
                    is ToolChoice.Specific -> mapOf("mode" to "ANY", "allowedFunctionNames" to listOf(c.name))
                }
                if (cfg != null) put("toolConfig", mapOf("functionCallingConfig" to cfg))
            }
            put(
                "generationConfig",
                buildMap<String, Any?> {
                    if (caps.acceptsTemperature) request.temperature?.let { put("temperature", it) }
                    put("maxOutputTokens", outputCap(request))
                    if (request.jsonMode && request.tools.isEmpty()) put("responseMimeType", "application/json")
                    request.reasoning?.let { r ->
                        val budget = r.budgetTokens ?: when (r.effort) {
                            ReasoningEffort.Low -> 1_024
                            ReasoningEffort.Medium -> 4_096
                            ReasoningEffort.High -> 12_000
                            null -> null
                        }
                        put(
                            "thinkingConfig",
                            buildMap<String, Any?> {
                                put("includeThoughts", true)
                                if (budget != null) put("thinkingBudget", budget)
                            },
                        )
                    }
                },
            )
        }
        val method = if (stream) "streamGenerateContent" else "generateContent"
        return WireCall(
            url = "$base/v1beta/models/${config.model}:$method",
            headers = headers,
            body = body,
            query = if (stream) mapOf("alt" to "sse") else emptyMap(),
        )
    }

    override fun parse(json: Map<String, Any?>): ChatResponse {
        J.obj(json["error"])?.let { throw ModelErrors.fromStream(it) }
        val acc = GeminiAccumulator(config.model)
        val cand = J.obj(J.list(json["candidates"]).firstOrNull())
            ?: throw ModelException(ModelErrorKind.Empty, "Gemini returned no answer (it may have been blocked).")
        acc.accept(json)
        return (acc.finish().last() as StreamEvent.Done).response
    }

    private fun stripUnsupported(v: Any?): Any? = when (v) {
        is Map<*, *> -> v.entries
            .filterNot { it.key == "additionalProperties" }
            .associate { (k, item) -> k.toString() to stripUnsupported(item) }
        is List<*> -> v.map { stripUnsupported(it) }
        else -> v
    }
}
