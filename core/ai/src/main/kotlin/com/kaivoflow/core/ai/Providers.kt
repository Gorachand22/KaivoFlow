package com.kaivoflow.core.ai

import com.kaivoflow.core.engine.HttpGateway
import com.kaivoflow.core.engine.HttpRequestSpec
import com.kaivoflow.core.engine.HttpResponseSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.net.URI

enum class ProviderKind(val key: String, val defaultBaseUrl: String) {
    OpenAiCompatible("openai", "https://api.openai.com/v1"),
    Anthropic("anthropic", "https://api.anthropic.com"),
    Gemini("gemini", "https://generativelanguage.googleapis.com"),
    Ollama("ollama", "http://localhost:11434/v1"),
    ;

    companion object {
        /** Unknown keys are an error, never a silent fallback to another provider's endpoint. */
        fun fromKey(key: String): ProviderKind? = entries.firstOrNull { it.key.equals(key.trim(), true) }
            ?: if (key.trim().equals("claude", true)) Anthropic else null
    }
}

/** Everything an adapter needs. The key lives in [apiKey] only and is sent in a header, never in a URL. */
data class ModelConfig(
    val provider: ProviderKind,
    val model: String,
    val baseUrl: String = "",
    val apiKey: ApiKey? = null,
    val timeoutMs: Long = 60_000,
    val policy: EndpointPolicy = EndpointPolicy(),
    val retry: RetryPolicy = RetryPolicy(),
)

object ChatModels {
    /** Builds one client. When [http] also implements [HttpStreamGateway], [ChatModelClient.stream] is incremental. */
    fun create(http: HttpGateway, config: ModelConfig): ChatModelClient = when (config.provider) {
        ProviderKind.OpenAiCompatible -> com.kaivoflow.core.ai.providers.OpenAiProviderClient(http, config)
        ProviderKind.Ollama -> com.kaivoflow.core.ai.providers.OllamaProviderClient(http, config)
        ProviderKind.Anthropic -> com.kaivoflow.core.ai.providers.AnthropicProviderClient(http, config)
        ProviderKind.Gemini -> com.kaivoflow.core.ai.providers.GeminiProviderClient(http, config)
    }

    /** [primary] first; on any failure the next of [fallbacks] gets the same request. */
    fun withFallbacks(primary: ChatModelClient, fallbacks: List<ChatModelClient>): ChatModelClient =
        if (fallbacks.isEmpty()) primary else FallbackModelClient(listOf(primary) + fallbacks)
}

/** One HTTP call as built by an adapter. */
internal class WireCall(val url: String, val headers: Map<String, String>, val body: Map<String, Any?>, val query: Map<String, String> = emptyMap())

/**
 * Shared request plumbing: endpoint check, no redirects, status mapping with the error taxonomy, retry with
 * classification, redacted errors, and the streaming loop. Adapters only build the request, read a
 * finished reply and provide a stream accumulator.
 */
internal abstract class HttpModelClient(private val http: HttpGateway, protected val config: ModelConfig) : ChatModelClient {
    private val endpoint = config.policy.require(config.baseUrl.ifBlank { config.provider.defaultBaseUrl })
    protected val base: String = endpoint.baseUrl
    private val redactor = Redactor(listOfNotNull(config.apiKey?.reveal()))
    private val streamGateway: HttpStreamGateway? = http as? HttpStreamGateway
    protected val caps: ModelCaps = ModelCapabilities.of(config.provider, config.model, runCatching { URI(base).host.orEmpty() }.getOrDefault(""))

    init {
        if (config.model.isBlank()) throw ModelException(ModelErrorKind.BadRequest, "Choose a model.")
    }

    protected abstract fun buildCall(request: ChatRequest, stream: Boolean): WireCall
    protected abstract fun parse(json: Map<String, Any?>): ChatResponse
    protected abstract fun newAccumulator(): StreamAccumulator

    /** True for newline-delimited JSON (Ollama), false for server-sent events. */
    protected open val ndjson: Boolean = false

    /** The output cap actually sent: never below what the model needs to think and still answer. */
    protected fun outputCap(request: ChatRequest): Int = maxOf(request.maxOutputTokens, caps.minOutputTokens)

    /** Key header name and value, or null for a local server that needs none. */
    protected fun requireKey(): ApiKey? {
        val key = config.apiKey?.takeIf { !it.isBlank }
        if (key == null && !(endpoint.isLocal || config.provider == ProviderKind.Ollama)) {
            throw ModelException(ModelErrorKind.Auth, "No API key is set for ${config.provider.key}. Add a credential.")
        }
        return key
    }

    /** Whether the replay of [data] is safe: only data written by this provider for this very model comes back. */
    protected fun replayable(data: Map<String, Any?>?): Map<String, Any?>? =
        data?.takeIf { it["_model"] == config.model }

    override suspend fun complete(request: ChatRequest): ChatResponse {
        checkTools(request)
        return config.retry.execute { _ ->
            val call = buildCall(request, false)
            val json = post(call)
            parse(json).let { if (it.model == null) it.copy(model = config.model) else it }
        }
    }

    private fun checkTools(request: ChatRequest) {
        val bad = request.tools.firstOrNull { !ToolRegistry.NAME_RE.matches(it.name) }
        if (bad != null) throw ModelException(ModelErrorKind.BadRequest, "The tool name \"${bad.name.take(40)}\" is not allowed by providers.")
    }

    private fun spec(call: WireCall, accept: String) = HttpRequestSpec(
        method = "POST",
        url = call.url,
        headers = call.headers + ("Content-Type" to "application/json") + ("Accept" to accept),
        query = call.query,
        body = call.body,
        timeoutMs = config.timeoutMs,
        followRedirects = false,
        failOnErrorStatus = false,
    )

    private fun transport(e: Throwable): ModelException {
        val raw = e.message ?: e::class.java.simpleName
        val safe = redactor.redact(raw).take(200)
        val timedOut = e is java.net.SocketTimeoutException || raw.contains("too long to answer", true) || raw.contains("timed out", true)
        return if (timedOut) ModelException(ModelErrorKind.Timeout, "The model did not answer in time: $safe")
        else ModelException(ModelErrorKind.Network, "The model could not be reached: $safe")
    }

    private suspend fun post(call: WireCall): Map<String, Any?> {
        val response: HttpResponseSpec = try {
            http.request(spec(call, "application/json"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelException) {
            throw e
        } catch (e: Throwable) {
            throw transport(e)
        }
        val json = J.body(response)
        if (response.status in 300..399) {
            throw ModelException(ModelErrorKind.Redirect, "The provider answered with a redirect, which is not followed.", response.status)
        }
        if (response.status !in 200..299) throw statusError(response.status, response.headers, json, response.bodyText)
        return json ?: throw ModelException(ModelErrorKind.Malformed, "The provider reply was not JSON.", response.status)
    }

    private fun statusError(status: Int, headers: Map<String, String>, json: Map<String, Any?>?, text: String): ModelException {
        val detail = (J.str(J.path(json, "error.message")) ?: J.str(J.path(json, "message")) ?: J.str(J.path(json, "error")) ?: text)
        val safe = redactor.redact(detail).replace(Regex("\\s+"), " ").take(200)
        return ModelErrors.fromStatus(status, headers, json, redactor.redact(text).take(2_000), safe)
    }

    override fun stream(request: ChatRequest): Flow<StreamEvent> {
        val sg = streamGateway ?: return super.stream(request)
        return flow {
            checkTools(request)
            var emitted = false
            config.retry.execute(onRetry = { info ->
                emit(StreamEvent.Retrying(info.retryNumber, info.delayMs, info.reason, emitted))
                emitted = false
            }) { _ ->
                val call = buildCall(request, true)
                val resp = try {
                    sg.open(spec(call, if (ndjson) "application/x-ndjson" else "text/event-stream"))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ModelException) {
                    throw e
                } catch (e: Throwable) {
                    throw transport(e)
                }
                if (resp.status in 300..399) throw ModelException(ModelErrorKind.Redirect, "The provider answered with a redirect, which is not followed.", resp.status)
                if (resp.status !in 200..299) {
                    val sb = StringBuilder()
                    try {
                        resp.lines.collect { if (sb.length < 4_000) sb.append(it).append('\n') }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) { /* the status is what matters */ }
                    val text = sb.toString()
                    throw statusError(resp.status, resp.headers, J.obj(J.parse(text)), text)
                }
                val acc = newAccumulator()
                val sse = SseParser()
                var chunks = 0
                var finished = false
                suspend fun handle(data: String): Boolean {
                    if (data == "[DONE]") return true
                    val obj = J.obj(J.parse(data)) ?: return false
                    chunks++
                    for (ev in acc.accept(obj)) { emitted = true; emit(ev) }
                    return false
                }
                try {
                    resp.lines.collect { line ->
                        if (finished) return@collect
                        if (ndjson) {
                            if (line.isNotBlank() && handle(line.trim())) finished = true
                        } else {
                            val ev = sse.feed(line)
                            if (ev != null && ev.data.isNotEmpty() && handle(ev.data)) finished = true
                        }
                    }
                    if (!finished && !ndjson) sse.end()?.let { if (it.data.isNotEmpty()) handle(it.data) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ModelException) {
                    throw e
                } catch (e: java.io.IOException) {
                    throw transport(e)
                } catch (e: com.kaivoflow.core.engine.KaivoException) {
                    throw transport(e)
                }
                if (chunks == 0) throw ModelException(ModelErrorKind.Malformed, "The provider stream had no readable data.", resp.status)
                if (!acc.terminated && !finished) throw ModelException(ModelErrorKind.Network, "The provider stream ended before the answer was complete.")
                for (ev in acc.finish()) {
                    emitted = true
                    emit(if (ev is StreamEvent.Done && ev.response.model == null) StreamEvent.Done(ev.response.copy(model = config.model)) else ev)
                }
            }
        }
    }
}

/** OpenAI Chat Completions wire helpers shared by the finished-reply parser and the stream accumulator. */
internal object OpenAiWire {
    fun usage(u: Map<String, Any?>) = Usage(
        J.long(u["prompt_tokens"]), J.long(u["completion_tokens"]),
        cachedPromptTokens = J.long(J.obj(u["prompt_tokens_details"])?.get("cached_tokens")),
        reasoningTokens = J.long(J.obj(u["completion_tokens_details"])?.get("reasoning_tokens")),
    )

    /** Servers such as DeepSeek want their hidden reasoning text back during a tool round; kept only for that. */
    fun messageData(thinking: String, hasToolCalls: Boolean, model: String): Map<String, Any?>? =
        if (thinking.isNotEmpty() && hasToolCalls) mapOf("openai.reasoning_content" to thinking, "_model" to model) else null
}

internal object AnthropicWire {
    fun finish(stop: String?, hasCalls: Boolean) = when (stop) {
        "tool_use" -> FinishReason.ToolCalls
        "end_turn", "stop_sequence" -> FinishReason.Stop
        "max_tokens" -> FinishReason.Length
        else -> if (hasCalls) FinishReason.ToolCalls else FinishReason.Other
    }

    fun messageData(blocks: List<Map<String, Any?>>, model: String): Map<String, Any?>? =
        if (blocks.isEmpty()) null else mapOf("anthropic.thinking_blocks" to blocks, "_model" to model)

    fun usage(u: Map<String, Any?>): Usage {
        val read = J.long(u["cache_read_input_tokens"]); val write = J.long(u["cache_creation_input_tokens"])
        return Usage(J.long(u["input_tokens"]) + read + write, J.long(u["output_tokens"]), cachedPromptTokens = read)
    }
}

internal object GeminiWire {
    fun usage(u: Map<String, Any?>): Usage {
        val thoughts = J.long(u["thoughtsTokenCount"])
        return Usage(J.long(u["promptTokenCount"]), J.long(u["candidatesTokenCount"]) + thoughts,
            cachedPromptTokens = J.long(u["cachedContentTokenCount"]), reasoningTokens = thoughts)
    }

    fun finish(reason: String?, hasCalls: Boolean) = when {
        hasCalls -> FinishReason.ToolCalls
        reason == "MAX_TOKENS" -> FinishReason.Length
        reason == "STOP" -> FinishReason.Stop
        else -> FinishReason.Other
    }

    fun callData(signature: String?, model: String): Map<String, Any?>? =
        signature?.let { mapOf("gemini.thoughtSignature" to it, "_model" to model) }

    fun messageData(textSignature: String?, model: String): Map<String, Any?>? =
        textSignature?.let { mapOf("gemini.textSignature" to it, "_model" to model) }
}

/** Modular provider clients mapped to their respective specialist classes */
internal typealias OpenAiCompatibleClient = com.kaivoflow.core.ai.providers.OpenAiProviderClient
internal typealias AnthropicClient = com.kaivoflow.core.ai.providers.AnthropicProviderClient
internal typealias GeminiClient = com.kaivoflow.core.ai.providers.GeminiProviderClient
internal typealias OllamaClient = com.kaivoflow.core.ai.providers.OllamaProviderClient
