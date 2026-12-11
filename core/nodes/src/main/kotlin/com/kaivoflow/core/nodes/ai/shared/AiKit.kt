package com.kaivoflow.core.nodes.ai.shared

import com.kaivoflow.core.ai.AgentLimits
import com.kaivoflow.core.ai.AgentLoop
import com.kaivoflow.core.ai.AgentResult
import com.kaivoflow.core.ai.ChatModelClient
import com.kaivoflow.core.ai.EndpointPolicy
import com.kaivoflow.core.ai.ProviderKind
import com.kaivoflow.core.ai.SchemaCheck
import com.kaivoflow.core.ai.StructuredOutputParser
import com.kaivoflow.core.engine.HttpRequestSpec
import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.Values
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.nodes.bearerToken
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException

/** One model call with the same safety as the Agent: redaction, fenced data, a time limit, and an optional checked JSON answer. */
internal class OneShot(private val ctx: StepContext, val slot: ModelSlot, private val client: ChatModelClient, private val timeoutMs: Long = 90_000) {
    suspend fun ask(system: String?, prompt: String, data: String?, schema: Any? = null): AgentResult {
        val parser = schema?.let { StructuredOutputParser(SchemaCheck.normalize(it) ?: fail("the answer format is not valid")) }
        val limits = AgentLimits(maxIterations = 1, maxToolCalls = 0, maxOutputTokens = slot.maxTokens, maxWallMs = timeoutMs)
        val r = AgentLoop(client, limits = limits, parser = parser, temperature = slot.temperature).run(system, prompt, data)
        if (!r.isSuccess) AiSlots.failure(ctx, r.error!!)
        return r
    }

    private fun fail(msg: String): Nothing = throw StepExecutionException(ctx.step.id, ctx.step.name, msg)

    companion object {
        suspend fun of(ctx: StepContext, factory: ChatModelFactory, timeoutMs: Long = 90_000): OneShot {
            val slot = AiSlots.slotFrom(ctx, ctx.resolved().toMap())
            return OneShot(ctx, slot, AiSlots.client(ctx, slot, factory), timeoutMs)
        }
    }
}

/** Turns text into vectors through the person's own embedding provider. KaivoFlow never proxies the call. */
fun interface EmbeddingClient {
    suspend fun embed(ctx: StepContext, config: EmbeddingConfig, texts: List<String>): List<FloatArray>

    companion object { val Default: EmbeddingClient = HttpEmbeddings }
}

data class EmbeddingConfig(val provider: String, val model: String, val credential: String, val baseUrl: String, val local: String) {
    val isLocalOnly get() = provider == "local"
}

internal object EmbeddingParams {
    val providerOptions = persistentListOf(
        ParamOption("local", "On this phone (words only, no internet)"),
        ParamOption("openai", "OpenAI-compatible"),
        ParamOption("gemini", "Google Gemini"),
        ParamOption("ollama", "Ollama (your own machine)"),
    )

    fun params(): List<ParamSpec> = listOf(
        ParamSpec("embedProvider", "Search by", ParamType.Select, default = "local", options = providerOptions, supportsExpression = false,
            hint = "On this phone finds passages by their words and needs no key. A model also understands meaning, like \"refund\" for \"money back\"."),
        ParamSpec("embedCredential", "API key credential", ParamType.Secret, showWhen = mapOf("embedProvider" to listOf("openai", "gemini"))),
        ParamSpec("embedModel", "Embedding model", ParamType.Text, placeholder = "text-embedding-3-small", supportsExpression = false,
            showWhen = mapOf("embedProvider" to listOf("openai", "gemini", "ollama"))),
        ParamSpec("embedBaseUrl", "Custom base URL", ParamType.Url, advanced = true, supportsExpression = false,
            showWhen = mapOf("embedProvider" to listOf("openai", "gemini", "ollama"))),
    )

    fun from(values: Map<String, Any?>): EmbeddingConfig {
        val provider = values["embedProvider"]?.toString()?.ifBlank { null } ?: "local"
        val model = values["embedModel"]?.toString()?.trim().orEmpty().ifBlank {
            when (provider) { "gemini" -> "text-embedding-004"; "ollama" -> "nomic-embed-text"; else -> "text-embedding-3-small" }
        }
        return EmbeddingConfig(provider, if (provider == "local") "" else model, values["embedCredential"]?.toString().orEmpty(),
            values["embedBaseUrl"]?.toString().orEmpty().trim(), if (provider == "ollama") "lan" else "none")
    }
}

internal object HttpEmbeddings : EmbeddingClient {
    override suspend fun embed(ctx: StepContext, config: EmbeddingConfig, texts: List<String>): List<FloatArray> {
        if (texts.isEmpty() || config.isLocalOnly) return emptyList()
        fun fail(msg: String): Nothing = throw StepExecutionException(ctx.step.id, ctx.step.name, msg)
        val kind = ProviderKind.fromKey(config.provider) ?: fail("unknown embedding provider \"${config.provider}\"")
        val key = if (config.credential.isBlank()) "" else try {
            ctx.credentials.resolve(config.credential).bearerToken()
        } catch (e: CancellationException) { throw e } catch (e: Throwable) { fail("the embedding credential could not be read from the vault") }
        val base = config.baseUrl.ifBlank { kind.defaultBaseUrl }.trimEnd('/')
        val policy = if (kind == ProviderKind.Ollama) EndpointPolicy(allowLoopback = true, allowPrivateLan = true) else EndpointPolicy()
        if (policy.check(base) is EndpointPolicy.Verdict.Blocked) fail("this embedding address is not allowed: use https to a public host, or Ollama for a local one")
        if (key.isBlank() && kind != ProviderKind.Ollama) fail("add an API key credential for embeddings")
        val out = ArrayList<FloatArray>()
        for (batch in texts.chunked(64)) {
            val (url, headers, body) = when (kind) {
                ProviderKind.Gemini -> Triple(
                    "${base.removeSuffix("/v1beta")}/v1beta/models/${config.model}:batchEmbedContents",
                    mapOf("x-goog-api-key" to key),
                    mapOf("requests" to batch.map { mapOf("model" to "models/${config.model}", "content" to mapOf("parts" to listOf(mapOf("text" to it)))) }),
                )
                ProviderKind.Ollama -> Triple("${base.removeSuffix("/v1")}/api/embed", emptyMap(), mapOf("model" to config.model, "input" to batch))
                ProviderKind.Anthropic -> fail("Anthropic has no embedding models: pick OpenAI, Gemini or Ollama for search by meaning")
                ProviderKind.OpenAiCompatible -> Triple("$base/embeddings", mapOf("Authorization" to "Bearer $key"), mapOf("model" to config.model, "input" to batch))
            }
            val res = ctx.http.request(HttpRequestSpec(method = "POST", url = url, headers = headers + ("Content-Type" to "application/json"), body = body, timeoutMs = 60_000))
            if (!res.isSuccess) fail("the embedding model returned HTTP ${res.status}: ${res.bodyText.take(200)}")
            val parsed = Values.asMap(res.body)
            val vectors: List<Any?> = when (kind) {
                ProviderKind.Gemini -> Values.asList(parsed["embeddings"]).map { Values.asMap(it)["values"] }
                ProviderKind.Ollama -> Values.asList(parsed["embeddings"])
                else -> Values.asList(parsed["data"]).sortedBy { (Values.asMap(it)["index"] as? Number)?.toInt() ?: 0 }.map { Values.asMap(it)["embedding"] }
            }
            if (vectors.size != batch.size) fail("the embedding model returned ${vectors.size} vectors for ${batch.size} texts")
            vectors.forEach { v -> out += Values.asList(v).map { (it as? Number)?.toFloat() ?: 0f }.toFloatArray() }
        }
        return out
    }
}
