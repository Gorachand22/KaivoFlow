package com.kaivoflow.feature.flows.ai.agent

import com.kaivoflow.core.data.CredentialRepository
import com.kaivoflow.core.data.WorkflowVariableRepository
import com.kaivoflow.core.engine.CredentialExpr
import com.kaivoflow.core.engine.GlobalScope
import com.kaivoflow.core.engine.UniversalResolver
import com.kaivoflow.core.engine.VariableResolution
import com.kaivoflow.core.expressions.KaivoExpressionEvaluator
import com.kaivoflow.core.model.CredentialItem
import com.kaivoflow.core.model.StepRunStatus
import com.kaivoflow.core.work.FlowEngine
import com.kaivoflow.feature.flows.ai.AiProviderConfig
import com.kaivoflow.feature.flows.ai.CredentialVaultBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs one test message through an agent exactly the way the Agent Builder's Test Run does: same credential choice, same
 * expression-resolved instructions and knowledge, same compiled AI Agent step and the same engine. The builder screen and Ask
 * AI's `test_agent` tool both use it, so a test from chat can never behave differently from a test in the builder.
 */
@Singleton
class AgentTestRunner @Inject constructor(
    private val credentialRepository: CredentialRepository,
    private val vault: CredentialVaultBridge,
    private val flowEngine: FlowEngine,
    private val variableRepository: WorkflowVariableRepository,
    private val agentRepository: AgentRepository,
) {
    data class Result(
        val ok: Boolean,
        /** What the person reads: the answer (or why it failed) plus the step, tool-call and token counts. */
        val text: String,
        val answer: String?,
        val durationMs: Long,
        val toolCalls: Int? = null,
        val iterations: Int? = null,
        val totalTokens: Int? = null,
        val unavailableTools: List<String> = emptyList(),
    )

    private val evaluator = KaivoExpressionEvaluator()
    private val resolver = UniversalResolver(evaluator)

    suspend fun run(
        agent: CustomAgent,
        prompt: String,
        /** The screen's credential list when it has one; loaded here otherwise. */
        knownCredentials: List<CredentialItem>? = null,
    ): Result {
        val start = System.currentTimeMillis()
        fun fail(message: String) = Result(false, "Could not run this agent.\n$message", null, System.currentTimeMillis() - start)

        val credentials = knownCredentials ?: aiCredentials()
        val defaultId = runCatching { AiProviderConfig.fromMap(credentialRepository.getFields("ai_provider_config")).credentialId }.getOrNull()
        val target = agent.credentialId?.let { id -> credentials.firstOrNull { it.id == id } }
            ?: credentials.firstOrNull { it.id == defaultId }
            ?: credentials.firstOrNull { it.type.contains("openai", ignoreCase = true) }
            ?: credentials.firstOrNull()
            ?: return fail("Add an AI credential first.")
        if (agent.model.isBlank()) return fail("Choose a model first.")

        val vars = VariableResolution.resolve(runCatching { variableRepository.resolveVariables(null) }.getOrNull().orEmpty(), evaluator).vars
        val scope = GlobalScope.build(vars, flowId = agent.id, flowName = agent.name)
        val cred = when (val loaded = vault.load(target.id, target.type, target.name) { type, stored -> CredentialExpr.resolveFields(type, stored, evaluator, scope) }) {
            is CredentialVaultBridge.Loaded.Failed -> return fail(loaded.message)
            is CredentialVaultBridge.Loaded.Ok -> loaded.credential
        }
        val system = when (val built = AgentPrompt.buildSystem(agent, resolver, scope)) {
            is AgentPrompt.Built.Ok -> built.text
            is AgentPrompt.Built.Failed -> return fail(built.message)
        }
        val children = runCatching { agentRepository.observeAgents().first() }.getOrDefault(emptyList())
            .filter { it.id != agent.id }.associateBy { it.id }
        val compiled = AgentFlowCompiler.compile(
            agent = agent,
            systemText = system,
            task = prompt,
            provider = cred.provider,
            model = agent.model,
            credentialId = target.id,
            baseUrl = cred.baseUrl,
            children = children,
            searchable = AgentPrompt.searchableKnowledge(agent, resolver, scope),
        )
        val run = try {
            flowEngine.testStep(compiled.flow, compiled.stepId, compiled.input)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fail(e.message ?: "The model call failed.")
        }
        val ok = run.status == StepRunStatus.Succeeded
        val item = run.output.firstOrNull()?.json.orEmpty()
        val answer = (item["answer"] as? String)?.takeIf { it.isNotBlank() }
        val meta = item["_ai"] as? Map<*, *>
        val toolCalls = (meta?.get("toolCalls") as? Number)?.toInt()
        val iterations = (meta?.get("iterations") as? Number)?.toInt()
        val tokens = (meta?.get("totalTokens") as? Number)?.toInt()
        val text = buildString {
            if (ok) append(answer ?: "The agent finished without an answer.") else append("Test failed.\n").append(run.error ?: "The agent could not finish.")
            if (meta != null) append("\n\n").append("Steps: ${meta["iterations"]} · tool calls: ${meta["toolCalls"]} · tokens: ${meta["totalTokens"]}")
            if (compiled.unavailableTools.isNotEmpty()) append("\n\nNot offered to the model: ").append(compiled.unavailableTools.joinToString("; "))
        }.trim()
        return Result(ok, text, answer, System.currentTimeMillis() - start, toolCalls, iterations, tokens, compiled.unavailableTools)
    }

    /** AI provider credentials only (the shared provider config row is not one). */
    suspend fun aiCredentials(): List<CredentialItem> =
        runCatching { credentialRepository.observeCredentials().first() }.getOrDefault(emptyList()).filter { c ->
            c.id != "ai_provider_config" && AI_TYPES.any { t -> c.type.contains(t, ignoreCase = true) }
        }

    companion object {
        val AI_TYPES = setOf(
            "openAiApi", "geminiApi", "anthropicApi", "ollamaApi",
            "credential_type_openai", "credential_type_gemini", "credential_type_claude", "credential_type_ollama",
        )
    }
}
