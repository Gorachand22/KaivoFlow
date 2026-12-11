package com.kaivoflow.feature.flows.ai.agent

import com.kaivoflow.core.ai.ProviderEndpoints
import com.kaivoflow.core.ai.StepTools
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.feature.flows.ai.AiProvider
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableMap

/**
 * Turns an Agent Builder agent into a one-Step Flow (`ai.agent`) so a Test Run goes through the real engine path
 * and follows the Test Step rule (audit 8.3): exactly that Step, its own input, test mode, never a production Run.
 * The Flow lives only in memory; it is never saved and it has no Spark, so nothing can be armed from it.
 *
 * Differences from the production compile ([AgentProductionCompiler]), on purpose and all listed here:
 *  1. Tools: a test marks every tool `allowUnattended = false`, so each one asks the person first (approve/deny card). Production
 *     uses the author's own `allowUnattended` flag and nobody is asked.
 *  2. A tool type with no implementation is left out with a note. Production refuses to publish instead.
 *  3. Instructions, knowledge and credential fields are resolved here, in the builder, against the workspace variables, then
 *     neutralised. Production hands the expressions to the engine, which resolves them at every run.
 *  4. The input is the person's test message. Production runs from a trigger item and builds the task from the trigger's objective
 *     plus the current date, time and zone; webhook data goes in as fenced untrusted data.
 *  5. No delivery Step (the answer is shown on the sheet). Production may add a notification Step.
 *  6. Memory, when on, uses the fixed key "test" in this Flow's own namespace. Production keys memory by trigger rules.
 *  7. It runs as a Test Step (never a production Run, nothing saved, nothing armed); no Spark, no hidden Flow.
 * The model, limits (steps, tool calls, tokens, time) and output field are the same in both.
 *
 * Instructions and knowledge are resolved before this point (spec P3, `AgentPrompt.buildSystem`) and then neutralised,
 * so the Step's own parameter resolver cannot read a `{{` in them as a second expression.
 */
object AgentFlowCompiler {
    const val STEP_ID = "agent-test-step"

    data class Compiled(
        val flow: Flow,
        val stepId: String,
        /** The input item for the test: the person's test message, nothing else. */
        val input: List<FlowData>,
        /** Tools the agent lists that have no implementation yet, as readable lines for the result note. */
        val unavailableTools: List<String>,
    )

    /** Agent tool types that map to a real Step. */
    internal val STEP_FOR_TYPE = mapOf(
        "device" to "device.notify",
        "web_search" to "net.http",
        "workflow" to "flow.subflow",
        "code" to "code.javascript",
        "http" to "net.http",
        "calendar" to "device.calendar_event",
        "contacts" to "device.contact",
        "table" to "logic.table",
        "file" to "device.file",
        "knowledge" to "ai.knowledge",
    )
    internal val FIXED_PARAMS = mapOf(
        "device.notify" to mapOf<String, Any?>("mode" to "notification"),
        // Search only: the agent may read a knowledge base, never change it. A tool's own params can name another base.
        "ai.knowledge" to mapOf<String, Any?>("operation" to "search", "collection" to "my_knowledge", "embedProvider" to "local", "topK" to 4),
    )

    /** Provider-safe, unique tool name; shared with the production compile so a tool has the same name in both. */
    internal fun toolName(t: AgentTool, step: String, used: MutableSet<String>): String {
        var name = t.name.lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').ifBlank { step.replace('.', '_') }.take(48)
        while (!used.add(name)) name = "${name.take(44)}_${used.size}"
        return name
    }

    /** Tool maps for one Step `tools` list. [unattended] says whether a tool may act when nobody is asked. */
    internal fun toolMaps(
        list: List<AgentTool>,
        webSearch: Boolean,
        unattended: (AgentTool) -> Boolean,
        rateLimit: Int?,
        onUnavailable: (AgentTool) -> Unit,
    ): List<Map<String, Any?>> {
        val used = HashSet<String>()
        val effective = ArrayList<AgentTool>(list.filter { it.isEnabled && it.type != SUB_AGENT_TYPE })
        if (webSearch && effective.none { it.type == "web_search" || it.name.contains("Search", ignoreCase = true) }) {
            effective.add(
                AgentTool(
                    type = "web_search",
                    name = "Web Search",
                    description = "Searches the web for up-to-date information, news, and answers",
                    isEnabled = true,
                    allowUnattended = true,
                    stepType = "net.http",
                    params = mapOf("url" to "https://api.duckduckgo.com/"),
                ),
            )
        }
        val out = ArrayList<Map<String, Any?>>()
        for (t in effective) {
            val step = if (t.stepType.isNotBlank()) t.stepType else STEP_FOR_TYPE[t.type]
            if (step == null) { onUnavailable(t); continue }
            val baseParams = FIXED_PARAMS[step] ?: emptyMap()
            out += buildMap {
                put("step", step)
                put("name", toolName(t, step, used))
                put("description", t.description.take(300).ifBlank { t.name })
                put("params", if (t.params.isNotEmpty()) baseParams + t.params else baseParams)
                put("allowUnattended", unattended(t))
                if (rateLimit != null) put("rateLimit", rateLimit)
            }
        }
        return out
    }

    /** The skills as the Step wants them: enabled, with instructions. Text is neutralised so a double brace is never read as an expression. */
    internal fun skillParams(agent: CustomAgent): List<Map<String, Any?>> =
        agent.skills.filter { it.isEnabled && it.instructions.isNotBlank() }.map {
            mapOf(
                "id" to skillId(it),
                "name" to StepTools.neutralize(it.name),
                "description" to StepTools.neutralize(it.description.take(300)),
                "instructions" to StepTools.neutralize(it.instructions),
            )
        }

    /** Skills a person added but never gave instructions: they cannot be loaded, so they are listed for a note. */
    internal fun skillsWithoutInstructions(agent: CustomAgent): List<AgentSkill> =
        agent.skills.filter { it.isEnabled && it.instructions.isBlank() }

    internal fun skillId(s: AgentSkill): String = s.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(64).ifBlank { "skill" }

    /** Sub-agents the Step can delegate to, plus the ones that cannot be built (missing agent). */
    internal data class SubAgentParams(val config: Map<String, Any?>?, val missing: List<String>)

    internal fun subAgentParams(agent: CustomAgent, children: Map<String, CustomAgent>, unattendedFromAuthor: Boolean): SubAgentParams {
        val cfg = agent.subAgents
        val enabled = cfg.agents.filter { it.isEnabled }
        if (enabled.isEmpty()) return SubAgentParams(null, emptyList())
        val missing = ArrayList<String>()
        val built = ArrayList<Map<String, Any?>>()
        val usedIds = HashSet<String>()
        for (item in enabled) {
            val child = children[item.agentId]
            if (child == null) { missing += item.name.ifBlank { item.agentId }; continue }
            var id = child.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(40).ifBlank { "agent" }
            while (!usedIds.add(id)) id = id.take(36) + "_" + usedIds.size
            val childTools = toolMaps(
                child.tools, child.webSearchEnabled,
                unattended = { if (unattendedFromAuthor) it.allowUnattended else false },
                rateLimit = child.settings.rateLimitPerTool.coerceIn(1, 100),
                onUnavailable = {},
            )
            val system = buildString {
                append(StepTools.neutralize(plain(child.instructions)))
                if (child.knowledge.isNotEmpty()) {
                    append("\n\nKnowledge you may use:\n")
                    child.knowledge.forEach { append("- ").append(StepTools.neutralize(it.title)).append(": ").append(StepTools.neutralize(plain(it.content))).append('\n') }
                }
            }.trim()
            built += buildMap {
                put("id", id)
                put("name", item.name.ifBlank { child.name })
                put("useWhen", item.useWhen)
                put("system", system.ifBlank { "You are ${child.name.ifBlank { "a specialist" }}." })
                if (childTools.isNotEmpty()) put("tools", childTools)
            }
        }
        if (built.isEmpty()) return SubAgentParams(null, missing)
        val routing = if (cfg.customModelRoutingEnabled) buildMap<String, String> {
            if (cfg.lowDifficultyModel.isNotBlank()) put("low", cfg.lowDifficultyModel)
            if (cfg.mediumDifficultyModel.isNotBlank()) put("medium", cfg.mediumDifficultyModel)
            if (cfg.highDifficultyModel.isNotBlank()) put("high", cfg.highDifficultyModel)
        } else emptyMap()
        return SubAgentParams(
            buildMap {
                put("maxCalls", cfg.maxChildren.coerceIn(1, 50))
                if (routing.isNotEmpty()) put("routing", routing)
                put("agents", built)
            },
            missing,
        )
    }

    /** A sub-agent's stored text as plain text. Expressions are not resolved for sub-agents, so their source text is kept. */
    private fun plain(stored: String): String = when (val v = com.kaivoflow.core.model.ExprFieldCodec.decode(stored)) {
        is com.kaivoflow.core.model.ParamValue.Expr -> v.text
        is com.kaivoflow.core.model.ParamValue.Fixed -> v.value?.toString().orEmpty()
    }

    /** The `reasoning` Step parameter: the effort in lower case, or null when the author left reasoning off. */
    internal fun reasoningParam(s: AgentSettings): String? = if (s.reasoningEnabled) s.reasoningEffort.trim().lowercase().takeIf { it in setOf("low", "medium", "high") } ?: "medium" else null

    const val SUB_AGENT_TYPE = "sub_agent"

    fun compile(
        agent: CustomAgent,
        systemText: String,
        task: String,
        provider: AiProvider,
        model: String,
        credentialId: String?,
        baseUrl: String,
        /** The agents this one may delegate to, by agent id. A missing one is left out and noted. */
        children: Map<String, CustomAgent> = emptyMap(),
        /** Knowledge too large for the instructions, already resolved; the Step searches it with a tool. */
        searchable: List<com.kaivoflow.core.ai.knowledge.KnowledgeDoc>? = null,
    ): Compiled {
        val unavailable = ArrayList<String>()
        // A test run asks a person before any tool acts; nothing here may run on its own.
        val tools = toolMaps(agent.tools, agent.webSearchEnabled, unattended = { false }, rateLimit = null) {
            unavailable += "${it.name} (${it.type}) has no implementation yet"
        }
        val sub = subAgentParams(agent, children, unattendedFromAuthor = false)
        sub.missing.forEach { unavailable += "sub-agent $it is no longer in your agents" }
        agent.skills.filter { it.isEnabled && it.instructions.isBlank() }.forEach { unavailable += "skill ${it.name} has no instructions" }
        val skills = skillParams(agent)
        val kind = provider.toKind()
        val chatModel = buildMap<String, Any?> {
            put("provider", kind.key)
            put("model", model)
            credentialId?.let { put("credential", it) }
            val base = ProviderEndpoints.normalizeBase(kind, baseUrl)
            if (base.isNotBlank()) put("baseUrl", base)
            // Only the explicit local provider may reach this phone or the home network.
            put("localAccess", if (kind.key == "ollama") "lan" else "none")
        }
        val params = buildMap<String, Any?> {
            put("prompt", StepTools.neutralize(task))
            put("system", StepTools.neutralize(systemText))
            put("chatModel", chatModel)
            if (tools.isNotEmpty()) put("tools", tools)
            if (skills.isNotEmpty()) put("skills", skills)
            sub.config?.let { put("subAgents", it) }
            searchable?.takeIf { it.isNotEmpty() }?.let { docs -> put("knowledge", docs.map { mapOf("title" to StepTools.neutralize(it.title), "content" to StepTools.neutralize(it.content)) }) }
            reasoningParam(agent.settings)?.let { put("reasoning", it) }
            put("toolConcurrency", agent.settings.toolCallConcurrency.coerceIn(1, 8))
            put("maxIterations", agent.settings.maxIterations.coerceIn(1, 50))
            put("maxToolCalls", agent.settings.maxToolCalls.coerceIn(0, 200))
            put("maxTotalTokens", agent.settings.maxTotalTokens.toLong().coerceAtLeast(1_000))
            if (agent.crossSessionMemoryEnabled) put("memory", mapOf("type" to "window", "maxMessages" to (agent.settings.memoryDepth * 2).coerceIn(2, 200), "key" to "test"))
            put("timeoutSeconds", agent.settings.timeoutSeconds.coerceIn(5, 600))
            put("outputField", "answer")
        }
        val step = StepNode(id = STEP_ID, type = "ai.agent", name = agent.name.ifBlank { "Agent" }, params = params.toImmutableMap(), x = 0f, y = 0f)
        val flow = Flow(id = "agent-test:${agent.id}", name = agent.name.ifBlank { "Agent" }, steps = persistentListOf(step))
        return Compiled(flow, STEP_ID, listOf(FlowData(json = mapOf("text" to task))), unavailable)
    }
}
