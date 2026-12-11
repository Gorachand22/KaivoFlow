package com.kaivoflow.feature.flows.ai

import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.ToolOutcome
import com.kaivoflow.core.ai.ToolRisk
import com.kaivoflow.core.data.FlowRepository
import com.kaivoflow.feature.flows.ai.agent.AgentKnowledgeItem
import com.kaivoflow.feature.flows.ai.agent.AgentLiveState
import com.kaivoflow.feature.flows.ai.agent.AgentRepository
import com.kaivoflow.feature.flows.ai.agent.AgentSession
import com.kaivoflow.feature.flows.ai.agent.AgentSettings
import com.kaivoflow.feature.flows.ai.agent.AgentSkill
import com.kaivoflow.feature.flows.ai.agent.AgentTestRunner
import com.kaivoflow.feature.flows.ai.agent.CustomAgent
import kotlinx.coroutines.flow.first
import com.kaivoflow.feature.flows.ai.agent.AgentTool as AgentCapability

/**
 * Ask AI builds and fixes Agents the way it builds Flows (n8n's agent-builder skill): it reads the person's agents, designs
 * a new one with real instructions, tools and skills, changes one in place, and test-runs it with the same runner the Agent
 * Builder uses. Writes go through [AgentRepository], so the builder screen shows every change at once. Publishing stays the
 * person's action in the builder: an always-on agent acts without anyone watching, so a chat never arms one.
 */
class AssistantAgentTools(
    private val agents: AgentRepository,
    private val flows: FlowRepository?,
    private val tester: AgentTestRunner?,
    private val liveStates: (suspend () -> Map<String, AgentLiveState>)? = null,
    private val redactor: Redactor = Redactor(),
) {
    private fun obj(props: Map<String, Any?>, required: List<String> = emptyList()) =
        mapOf("type" to "object", "properties" to props, "required" to required, "additionalProperties" to false)
    private val str = mapOf("type" to "string")
    private val int = mapOf("type" to "integer")
    private val bool = mapOf("type" to "boolean")
    private val toolSpec = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "type" to mapOf("type" to "string", "enum" to TOOL_TYPES.keys.toList()),
            "name" to str,
            "useWhen" to str,
            "flowId" to str,
        ),
        "required" to listOf("type", "name", "useWhen"),
        "additionalProperties" to false,
    )
    private val skillSpec = mapOf(
        "type" to "object",
        "properties" to mapOf("name" to str, "description" to str, "instructions" to str),
        "required" to listOf("name", "description", "instructions"),
        "additionalProperties" to false,
    )
    private val settingsSpec = obj(
        mapOf(
            "maxIterations" to int,
            "maxToolCalls" to int,
            "timeoutSeconds" to int,
            "reasoning" to bool,
            "deliverResult" to mapOf("type" to "string", "enum" to listOf(AgentSettings.DELIVER_NOTIFICATION, AgentSettings.DELIVER_NONE)),
        ),
    )

    private inner class Impl(
        override val name: String,
        override val description: String,
        override val parameters: Map<String, Any?>,
        override val risk: ToolRisk,
        override val timeoutMs: Long? = null,
        private val handler: suspend (Map<String, Any?>) -> ToolOutcome,
    ) : AgentTool {
        override suspend fun execute(arguments: Map<String, Any?>): ToolOutcome = handler(arguments)
    }

    private fun out(text: String, error: Boolean = false) = ToolOutcome(redactor.redact(text), isError = error)

    val all: List<AgentTool> get() = listOf(listAgents, getAgent, capabilities, createAgent, updateAgent, testAgent)

    private val listAgents = Impl(
        "list_agents",
        "Lists the person's AI Agents: id, name, model, tools, skills and whether it runs 24/7. Use before changing or testing an agent.",
        obj(emptyMap()),
        ToolRisk.Read,
    ) {
        val list = agents.observeAgents().first()
        if (list.isEmpty()) return@Impl out("No agents yet. Create one with create_agent.")
        val live = runCatching { liveStates?.invoke() }.getOrNull().orEmpty()
        out(list.joinToString("\n") { a ->
            "- id: \"${a.id}\", name: \"${a.name}\", model: ${a.model.ifBlank { "not set" }}, tools: ${a.tools.count { it.isEnabled }}, " +
                "skills: ${a.skills.count { it.isEnabled }}, status: ${statusOf(live[a.id])}, tests: ${a.sessions.size}"
        })
    }

    private val getAgent = Impl(
        "get_agent",
        "Reads one agent's full setup (instructions, tools, skills, knowledge titles, sub-agents, limits) and its last test results. Read it before you change it.",
        obj(mapOf("agentId" to str), listOf("agentId")),
        ToolRisk.Read,
    ) { args ->
        val a = find(args) ?: return@Impl out("No agent with that id. Call list_agents.", true)
        out(describe(a))
    }

    private val capabilities = Impl(
        "agent_capabilities",
        "What an agent can be given: tool types and when to use each, Flows that can be attached as tools, and the limits. Call before designing an agent's tools.",
        obj(emptyMap()),
        ToolRisk.Read,
    ) {
        val flowList = runCatching { flows?.all().orEmpty() }.getOrDefault(emptyList())
        out(buildString {
            appendLine("Tool types (type: use when):")
            TOOL_TYPES.forEach { (type, why) -> appendLine("- $type: $why") }
            appendLine()
            if (flowList.isEmpty()) appendLine("No saved Flows to attach. Build one first when a tool must run several steps in order.")
            else {
                appendLine("Flows that can be attached as a \"workflow\" tool (pass flowId):")
                flowList.take(40).forEach { appendLine("- flowId: \"${it.id}\", name: \"${it.name}\", steps: ${it.steps.size}") }
            }
            appendLine()
            appendLine("Limits: maxIterations 1-50, maxToolCalls 1-100, timeoutSeconds 10-600. Tools act only after the person approves, except where they allow 24/7 use in the builder.")
        })
    }

    private val createAgent = Impl(
        "create_agent",
        "Creates a new AI Agent with real instructions (identity, purpose, rules, steps), tools and optional skills. Never leave instructions empty. Returns the new agent's id.",
        obj(
            mapOf(
                "name" to str,
                "emoji" to str,
                "instructions" to str,
                "model" to str,
                "tools" to mapOf("type" to "array", "items" to toolSpec),
                "skills" to mapOf("type" to "array", "items" to skillSpec),
                "knowledge" to mapOf(
                    "type" to "array",
                    "items" to obj(mapOf("title" to str, "content" to str), listOf("title", "content")),
                ),
                "webSearch" to bool,
                "settings" to settingsSpec,
            ),
            listOf("name", "instructions"),
        ),
        ToolRisk.WritePersist,
    ) { args ->
        val name = (args["name"] as? String)?.trim().orEmpty()
        val instructions = (args["instructions"] as? String)?.trim().orEmpty()
        if (name.isBlank()) return@Impl out("Give the agent a name.", true)
        if (instructions.length < 40) return@Impl out("Write real instructions (who the agent is, its job, its rules and steps); placeholders are not accepted.", true)
        val base = CustomAgent(name = name.take(60), instructions = instructions)
        val (tools, toolNotes) = parseTools(args["tools"])
        val agent = base.copy(
            iconEmoji = (args["emoji"] as? String)?.takeIf { it.isNotBlank() }?.take(4) ?: base.iconEmoji,
            model = (args["model"] as? String)?.takeIf { it.isNotBlank() } ?: base.model,
            tools = tools,
            skills = parseSkills(args["skills"]),
            knowledge = parseKnowledge(args["knowledge"]),
            webSearchEnabled = args["webSearch"] as? Boolean ?: false,
            settings = applySettings(base.settings, args["settings"]),
        )
        agents.saveAgent(agent)
        out(buildString {
            appendLine("Created agent \"${agent.name}\" (id: \"${agent.id}\") with ${agent.tools.size} tool(s) and ${agent.skills.size} skill(s).")
            toolNotes.forEach { appendLine("Note: $it") }
            append("It is saved as a draft. Test it with test_agent; the person publishes it (24/7) from the Agent Builder.")
        })
    }

    private val updateAgent = Impl(
        "update_agent",
        "Changes an existing agent in place: replace instructions, rename, add or remove tools and skills, add knowledge, change limits. Read it with get_agent first. Only what you pass changes.",
        obj(
            mapOf(
                "agentId" to str,
                "name" to str,
                "instructions" to str,
                "model" to str,
                "addTools" to mapOf("type" to "array", "items" to toolSpec),
                "removeTools" to mapOf("type" to "array", "items" to str),
                "addSkills" to mapOf("type" to "array", "items" to skillSpec),
                "removeSkills" to mapOf("type" to "array", "items" to str),
                "addKnowledge" to mapOf(
                    "type" to "array",
                    "items" to obj(mapOf("title" to str, "content" to str), listOf("title", "content")),
                ),
                "webSearch" to bool,
                "settings" to settingsSpec,
            ),
            listOf("agentId"),
        ),
        ToolRisk.WritePersist,
    ) { args ->
        val a = find(args) ?: return@Impl out("No agent with that id. Call list_agents.", true)
        val changes = mutableListOf<String>()
        var next = a
        (args["name"] as? String)?.trim()?.takeIf { it.isNotBlank() && it != a.name }?.let { next = next.copy(name = it.take(60)); changes += "renamed to \"$it\"" }
        (args["instructions"] as? String)?.trim()?.takeIf { it.isNotBlank() }?.let {
            if (it.length < 40) return@Impl out("Instructions must be real (who it is, its job, rules and steps).", true)
            next = next.copy(instructions = it); changes += "instructions replaced"
        }
        (args["model"] as? String)?.trim()?.takeIf { it.isNotBlank() }?.let { next = next.copy(model = it); changes += "model set to $it" }
        val removeTools = stringList(args["removeTools"])
        if (removeTools.isNotEmpty()) {
            val before = next.tools.size
            next = next.copy(tools = next.tools.filterNot { t -> removeTools.any { it.equals(t.id, true) || it.equals(t.name, true) } })
            changes += "${before - next.tools.size} tool(s) removed"
        }
        val (added, notes) = parseTools(args["addTools"])
        if (added.isNotEmpty()) { next = next.copy(tools = next.tools + added); changes += "${added.size} tool(s) added" }
        val removeSkills = stringList(args["removeSkills"])
        if (removeSkills.isNotEmpty()) {
            next = next.copy(skills = next.skills.filterNot { s -> removeSkills.any { it.equals(s.id, true) || it.equals(s.name, true) } })
            changes += "skills removed"
        }
        val skills = parseSkills(args["addSkills"])
        if (skills.isNotEmpty()) { next = next.copy(skills = next.skills + skills); changes += "${skills.size} skill(s) added" }
        val knowledge = parseKnowledge(args["addKnowledge"])
        if (knowledge.isNotEmpty()) { next = next.copy(knowledge = next.knowledge + knowledge); changes += "${knowledge.size} knowledge note(s) added" }
        (args["webSearch"] as? Boolean)?.let { next = next.copy(webSearchEnabled = it); changes += "web search ${if (it) "on" else "off"}" }
        if (args["settings"] != null) { next = next.copy(settings = applySettings(next.settings, args["settings"])); changes += "limits updated" }
        if (next == a) return@Impl out("Nothing changed: pass at least one field to change.")
        agents.saveAgent(next.copy(updatedAt = System.currentTimeMillis()))
        out(buildString {
            appendLine("Updated \"${next.name}\": ${changes.joinToString(", ")}.")
            notes.forEach { appendLine("Note: $it") }
            val live = runCatching { liveStates?.invoke()?.get(a.id) }.getOrNull()
            if (live is AgentLiveState.Live) append("It runs 24/7: the person must republish it in the Agent Builder for these changes to go live.")
        }.trim())
    }

    private val testAgent = Impl(
        "test_agent",
        "Sends one test message to an agent and returns its answer, steps and tool calls. It runs the agent's real tools (they still ask the person before acting). Use it to reproduce a reported problem and to confirm a fix; do not run the same check twice.",
        obj(mapOf("agentId" to str, "message" to str), listOf("agentId", "message")),
        ToolRisk.ExternalEffect,
        timeoutMs = 180_000,
    ) { args ->
        val runner = tester ?: return@Impl out("Agent tests are not available here.", true)
        val a = find(args) ?: return@Impl out("No agent with that id. Call list_agents.", true)
        val message = (args["message"] as? String)?.trim().orEmpty()
        if (message.isBlank()) return@Impl out("Pass the message the agent should receive.", true)
        val r = runner.run(a, message)
        // The test lands in the agent's history like a test from the builder.
        runCatching {
            val fresh = agents.agentById(a.id) ?: a
            agents.saveAgent(fresh.copy(sessions = (listOf(AgentSession(status = if (r.ok) "Success" else "Error", prompt = message, response = r.text, durationMs = r.durationMs)) + fresh.sessions).take(50)))
        }
        out((if (r.ok) "Test passed in ${r.durationMs}ms.\n" else "Test failed after ${r.durationMs}ms.\n") + r.text, error = !r.ok)
    }

    // ---------------------------------------------------------------- helpers

    private suspend fun find(args: Map<String, Any?>): CustomAgent? {
        val id = (args["agentId"] as? String)?.trim().orEmpty()
        if (id.isBlank()) return null
        return agents.agentById(id) ?: agents.observeAgents().first().firstOrNull { it.name.equals(id, true) }
    }

    private fun statusOf(state: AgentLiveState?): String = when (state) {
        is AgentLiveState.Live -> if (state.changesNotLive) "live (has unpublished changes)" else "live 24/7"
        is AgentLiveState.Paused -> "paused"
        null, AgentLiveState.NotPublished -> "draft"
        else -> state.javaClass.simpleName.lowercase()
    }

    private fun describe(a: CustomAgent): String = buildString {
        appendLine("Agent \"${a.name}\" (id: \"${a.id}\") ${a.iconEmoji}")
        appendLine("Model: ${a.provider.name} / ${a.model.ifBlank { "not set" }}")
        appendLine("Instructions:")
        appendLine(a.instructions.ifBlank { "(empty: the agent has no instructions yet)" }.take(4_000))
        appendLine()
        appendLine("Tools (${a.tools.size}):")
        if (a.tools.isEmpty()) appendLine("- none")
        a.tools.forEach { t ->
            appendLine("- id: \"${t.id}\", type: ${t.type}, name: \"${t.name}\", use when: ${t.description.ifBlank { "-" }}, on: ${t.isEnabled}, 24/7 allowed: ${t.allowUnattended}" +
                (t.params["flowId"]?.let { ", flowId: \"$it\"" } ?: ""))
        }
        appendLine("Web search: ${a.webSearchEnabled}")
        appendLine("Skills (${a.skills.size}):")
        a.skills.forEach { s -> appendLine("- id: \"${s.id}\", \"${s.name}\": ${s.description} (on: ${s.isEnabled}${if (s.instructions.isBlank()) ", NO INSTRUCTIONS" else ""})") }
        if (a.knowledge.isNotEmpty()) appendLine("Knowledge: " + a.knowledge.joinToString { "\"${it.title}\"" })
        if (a.subAgents.agents.isNotEmpty()) appendLine("Sub-agents: " + a.subAgents.agents.joinToString { "${it.name} (use when ${it.useWhen})" })
        val st = a.settings
        appendLine("Limits: maxIterations ${st.maxIterations}, maxToolCalls ${st.maxToolCalls}, timeout ${st.timeoutSeconds}s, tokens ${st.maxTotalTokens}, reasoning ${if (st.reasoningEnabled) st.reasoningEffort else "off"}, result: ${st.deliverResult}")
        if (a.sessions.isNotEmpty()) {
            appendLine()
            appendLine("Last tests:")
            a.sessions.take(3).forEach { s -> appendLine("- [${s.status}] \"${s.prompt.take(120)}\" -> ${s.response.take(300).replace('\n', ' ')}") }
        }
    }.trim()

    private fun parseTools(raw: Any?): Pair<List<AgentCapability>, List<String>> {
        val notes = mutableListOf<String>()
        val list = (raw as? List<*>).orEmpty().mapNotNull { entry ->
            val m = entry as? Map<*, *> ?: return@mapNotNull null
            val type = (m["type"] as? String)?.trim().orEmpty()
            val name = (m["name"] as? String)?.trim().orEmpty()
            val useWhen = (m["useWhen"] as? String)?.trim().orEmpty()
            if (type !in TOOL_TYPES) { notes += "tool type \"$type\" is not supported and was skipped"; return@mapNotNull null }
            if (type == "workflow") {
                val flowId = (m["flowId"] as? String)?.trim().orEmpty()
                if (flowId.isBlank()) { notes += "workflow tool \"$name\" needs a flowId (see agent_capabilities) and was skipped"; return@mapNotNull null }
                AgentCapability(
                    type = "workflow", name = name.ifBlank { "Run Workflow" }, description = useWhen,
                    stepType = "flow.subflow", params = mapOf("flowId" to flowId, "useWhen" to useWhen),
                )
            } else {
                AgentCapability(type = type, name = name.ifBlank { type }, description = useWhen)
            }
        }
        return list to notes
    }

    private fun parseSkills(raw: Any?): List<AgentSkill> = (raw as? List<*>).orEmpty().mapNotNull { entry ->
        val m = entry as? Map<*, *> ?: return@mapNotNull null
        val name = (m["name"] as? String)?.trim().orEmpty()
        val instructions = (m["instructions"] as? String)?.trim().orEmpty()
        if (name.isBlank() || instructions.isBlank()) return@mapNotNull null
        AgentSkill(name = name.take(60), description = (m["description"] as? String)?.trim().orEmpty().take(300), instructions = instructions)
    }

    private fun parseKnowledge(raw: Any?): List<AgentKnowledgeItem> = (raw as? List<*>).orEmpty().mapNotNull { entry ->
        val m = entry as? Map<*, *> ?: return@mapNotNull null
        val title = (m["title"] as? String)?.trim().orEmpty()
        val content = (m["content"] as? String)?.trim().orEmpty()
        if (title.isBlank() || content.isBlank()) null else AgentKnowledgeItem(title = title.take(80), content = content)
    }

    private fun applySettings(s: AgentSettings, raw: Any?): AgentSettings {
        val m = raw as? Map<*, *> ?: return s
        fun n(key: String) = (m[key] as? Number)?.toInt()
        return s.copy(
            maxIterations = n("maxIterations")?.coerceIn(1, 50) ?: s.maxIterations,
            maxToolCalls = n("maxToolCalls")?.coerceIn(1, 100) ?: s.maxToolCalls,
            timeoutSeconds = n("timeoutSeconds")?.coerceIn(10, 600) ?: s.timeoutSeconds,
            reasoningEnabled = m["reasoning"] as? Boolean ?: s.reasoningEnabled,
            deliverResult = (m["deliverResult"] as? String)?.takeIf { it == AgentSettings.DELIVER_NOTIFICATION || it == AgentSettings.DELIVER_NONE } ?: s.deliverResult,
        )
    }

    private fun stringList(raw: Any?): List<String> = (raw as? List<*>).orEmpty().mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotBlank) }

    companion object {
        /** Tool types an agent can use and when; every one maps to a real Step (see AgentFlowCompiler.STEP_FOR_TYPE). */
        val TOOL_TYPES = linkedMapOf(
            "workflow" to "run one of the person's saved Flows (pass flowId) when a job needs several steps in order",
            "http" to "call a web API or fetch a page",
            "web_search" to "look up current information on the web",
            "device" to "show a notification on the phone",
            "calendar" to "read or create calendar events",
            "contacts" to "look up a contact",
            "table" to "read or write the person's data tables",
            "file" to "read or write a file on the phone",
            "code" to "run a small JavaScript calculation or transformation",
        )
    }
}
