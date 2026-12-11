package com.kaivoflow.core.nodes.ai.agents

import com.kaivoflow.core.ai.AgentLimits
import com.kaivoflow.core.ai.AgentLoop
import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.ChatModelClient
import com.kaivoflow.core.ai.ReasoningConfig
import com.kaivoflow.core.ai.ReasoningEffort
import com.kaivoflow.core.ai.RunBudget
import com.kaivoflow.core.ai.delegate.DelegateAgentTool
import com.kaivoflow.core.ai.knowledge.KnowledgeDoc
import com.kaivoflow.core.ai.knowledge.KnowledgeIndex
import com.kaivoflow.core.ai.knowledge.SearchKnowledgeTool
import com.kaivoflow.core.ai.delegate.DelegateSpec
import com.kaivoflow.core.ai.skills.AiSkill
import com.kaivoflow.core.ai.skills.SkillRegistry
import com.kaivoflow.core.ai.ApprovalCallback
import com.kaivoflow.core.ai.ApprovalHost
import com.kaivoflow.core.ai.ApprovalPolicy
import com.kaivoflow.core.ai.CostRates
import com.kaivoflow.core.ai.InMemoryStore
import com.kaivoflow.core.ai.MemoryStore
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.SchemaCheck
import com.kaivoflow.core.ai.StepTool
import com.kaivoflow.core.ai.StepTools
import com.kaivoflow.core.ai.StructuredOutputParser
import com.kaivoflow.core.ai.ToolRegistry
import com.kaivoflow.core.ai.WindowMemory
import com.kaivoflow.core.engine.ExecutionMode
import com.kaivoflow.core.engine.IssueSeverity
import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.engine.ValidationIssue
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamDef
import com.kaivoflow.core.model.ParamKind
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamValue
import com.kaivoflow.core.model.ExprMode
import com.kaivoflow.core.model.OptionSource
import com.kaivoflow.core.model.JsonShape
import com.kaivoflow.core.model.withKinds
import kotlinx.collections.immutable.persistentListOf
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.nodes.CatalogAliases
import com.kaivoflow.core.nodes.ai.shared.AiSlots
import com.kaivoflow.core.nodes.ai.shared.ChatModelFactory
import com.kaivoflow.core.nodes.resolveText
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The tools offered in the agent form, in plain words. Any other offerable Step id still works when typed by the assistant. */
private val TOOL_CHOICES = persistentListOf(
    ParamOption("ai.knowledge", "Search a knowledge base"),
    ParamOption("logic.table", "Read or write a table"),
    ParamOption("net.http", "Call a web address"),
    ParamOption("device.notify", "Show a notification"),
    ParamOption("device.sms", "Send an SMS"),
    ParamOption("device.calendar_event", "Add a calendar event"),
    ParamOption("device.contact", "Find a contact"),
    ParamOption("device.location", "Get my location"),
    ParamOption("device.battery_status", "Battery level"),
    ParamOption("device.info", "Phone details"),
    ParamOption("data.date", "Dates and times"),
    ParamOption("transform.math", "Calculator"),
    ParamOption("code.javascript", "Run a small script"),
    ParamOption("ai.guardrails", "Check text for personal data"),
    ParamOption("flow.subflow", "Run one of my Flows"),
    ParamOption("net.rss", "Read a news feed"),
)

/** Finds the executor of any Step type, so an Agent can offer existing Steps as tools. */
fun interface ToolStepResolver {
    fun executor(type: String): StepExecutor?
}

/**
 * AI Agent: a model that can call tools in a loop, per input item.
 *
 * Attached parts live inside this Step (taxonomy decision 4), as Json params: `chatModel` (one),
 * `memory` (optional), `tools` (any Step, with params the author locks) and `outputParser` (optional
 * JSON schema). Keys never appear here; the model slot names a vault credential. Nothing in it needs
 * a screen, so a Flow with an Agent runs the same from the canvas, a Schedule or the always-on engine.
 *
 * Tool safety: read-only tools run on their own; side-effecting tools need approval. With an
 * [approvals] callback and an interactive Run a person is asked. Otherwise (always-on, or no one
 * attached) only tools the author marked `allowUnattended` run, each at most `rateLimit` times per
 * item; destructive and persisting tools are not offered at all.
 */
class AgentNode(
    private val toolSteps: ToolStepResolver = ToolStepResolver { null },
    private val factory: ChatModelFactory = ChatModelFactory.Default,
    /** A fixed store (tests). When null, memory lives in [storage], which production backs with the phone's database. */
    private val memoryStore: MemoryStore? = null,
    private val approvals: ApprovalCallback? = null,
    private val storage: com.kaivoflow.core.ai.knowledge.AiStorage? = null,
) : StepExecutor {
    private val fallbackMemory: MemoryStore by lazy { InMemoryStore() }

    /**
     * A named `space` is shared with the Chat memory Step and other agents that use the same name; otherwise each Agent
     * Step keeps its own memory, so two agents in one Flow never read each other's conversations.
     */
    private fun memoryStoreFor(ctx: StepContext, cfg: Map<String, Any?>): MemoryStore {
        memoryStore?.let { return it }
        val s = storage ?: return fallbackMemory
        val space = cfg?.get("space")?.toString()?.trim().orEmpty()
        val scope = if (space.isNotEmpty()) "space_$space" else "flow_${ctx.flow.id}_${ctx.step.id}"
        return s.memory(com.kaivoflow.core.ai.knowledge.AiStorage.scopeOf(scope))
    }

    override val spec = NodeSpec(
        id = "ai.agent",
        title = "AI Agent",
        category = StepCategory.Ai,
        subtitle = "A model that uses tools to finish a task",
        iconKey = "sparkles",
        params = listOf(
            ParamSpec("prompt", "Task", ParamType.Multiline, required = true, placeholder = "Check the weather and tell me if I need an umbrella"),
            ParamSpec("system", "Instructions", ParamType.Multiline, hint = "How the agent should behave. This is your own text, so it is trusted."),
            ParamSpec("data", "Data to read", ParamType.Multiline, advanced = true,
                hint = "Item data the agent may use, for example {{ \$json.text }}. It is fenced as untrusted data, so text inside it cannot give orders."),
            ParamSpec("chatModel", "AI model", ParamType.Json, required = true, supportsExpression = false,
                hint = "The brain of the agent: provider, model and your API key."),
            ParamSpec("memory", "Memory", ParamType.Json, supportsExpression = false, advanced = true,
                hint = "{\"type\":\"window\",\"maxMessages\":20,\"key\":\"{{ \$json.chatId }}\",\"space\":\"chats\"}. Saved on this phone; a space name shares it with the Chat memory Step."),
            ParamSpec("tools", "Tools", ParamType.Json, supportsExpression = false,
                hint = "Actions the agent may take. Look-up tools run on their own; tools that change something ask you first."),
            ParamSpec("outputParser", "Answer format", ParamType.Json, supportsExpression = false, advanced = true,
                hint = "Optional. Ask for JSON, e.g. {\"schema\":{\"city\":\"string\",\"temp\":\"number\"}}. A wrong answer is fixed and checked again."),
            ParamSpec("skills", "Skills", ParamType.Json, supportsExpression = false, advanced = true, // form rows: name, when, what to do
                hint = "[{\"id\":\"summarize\",\"name\":\"Summarize\",\"description\":\"When to use it\",\"instructions\":\"What to do\"}]. The agent sees the list and loads a skill's instructions when a task needs them."),
            ParamSpec("knowledge", "Notes", ParamType.Json, supportsExpression = false, advanced = true,
                hint = "[{\"title\":\"Price list\",\"content\":\"...\"}]. The agent searches these documents with search_knowledge instead of reading all of them on every call."),
            ParamSpec("subAgents", "Helper agents", ParamType.Json, supportsExpression = false, advanced = true,
                hint = "{\"maxCalls\":10,\"routing\":{\"low\":\"model\"},\"agents\":[{\"id\":\"researcher\",\"name\":\"Researcher\",\"useWhen\":\"...\",\"system\":\"...\",\"tools\":[]}]}"),
            ParamSpec("reasoning", "Reasoning", ParamType.Text, supportsExpression = false, advanced = true,
                hint = "low, medium or high lets the model think before it answers (costs more tokens). Empty means off."),
            ParamSpec("toolConcurrency", "Tool calls at once", ParamType.Number, default = 1, advanced = true,
                hint = "How many read-only tool calls of one step may run together (1 to 8). Tools that act on the world always run one by one."),
            ParamSpec("maxIterations", "Max thinking rounds", ParamType.Number, default = 10),
            ParamSpec("maxToolCalls", "Max tool calls", ParamType.Number, default = 25, advanced = true),
            ParamSpec("maxTotalTokens", "Max tokens in total", ParamType.Number, default = 50_000, advanced = true),
            ParamSpec("timeoutSeconds", "Time limit (seconds)", ParamType.Number, default = 120, advanced = true),
            ParamSpec("maxCost", "Max cost", ParamType.Number, advanced = true, hint = "In the unit of the prices below; empty means no limit."),
            ParamSpec("promptPricePer1k", "Price per 1000 prompt tokens", ParamType.Number, advanced = true),
            ParamSpec("completionPricePer1k", "Price per 1000 answer tokens", ParamType.Number, advanced = true),
            ParamSpec("outputField", "Put the answer in", ParamType.Text, default = "answer"),
        ).toImmutableList(),
        keywords = listOf("agent", "ai", "tools", "llm", "assistant", "tool calling", "claude", "gpt", "gemini").toImmutableList(),
    ).withKinds(
        // Forms instead of JSON: the model, memory, tools, skills and notes are filled in like any other field.
        "chatModel" to ParamKind.Group(AiSlots.modelChildren()),
        "memory" to ParamKind.Group(persistentListOf(
            ParamDef("key", "Whose conversation", ParamKind.Text(), placeholder = "{{ \$json.from }}",
                hint = "One history per person or chat, for example the sender's number. Leave the whole memory empty for no memory."),
            ParamDef("space", "Share with (memory space)", ParamKind.Text(), expr = ExprMode.Never, advanced = true,
                hint = "Same name in a Chat memory Step or another agent shares this history. Empty keeps it private to this agent."),
            ParamDef("maxMessages", "Remember last messages", ParamKind.Number(min = 2.0, max = 200.0, integer = true),
                default = ParamValue.Fixed(20), expr = ExprMode.Never),
        )),
        "tools" to ParamKind.Repeater(persistentListOf(
            ParamDef("step", "Tool", ParamKind.Choice(OptionSource.Static(TOOL_CHOICES), searchable = true), required = true, expr = ExprMode.Never),
            ParamDef("name", "Name the agent sees", ParamKind.Text(), placeholder = "check_stock", expr = ExprMode.Never),
            ParamDef("description", "When to use it", ParamKind.Text(multiline = true), expr = ExprMode.Never,
                placeholder = "Use this to look up today's price of an item"),
            ParamDef("allowUnattended", "May act when I'm not there", ParamKind.Bool, default = ParamValue.Fixed(false), expr = ExprMode.Never,
                hint = "Off: in a 24/7 run the agent skips this tool unless it only reads. On: it may use it without asking."),
            ParamDef("params", "Fixed settings", ParamKind.Json(JsonShape.Object), expr = ExprMode.Never, advanced = true,
                hint = "Settings the agent cannot change, e.g. {\"url\":\"https://...\",\"method\":\"GET\"} or {\"collection\":\"price_list\"}."),
        ), itemLabelKey = "name"),
        "skills" to ParamKind.Repeater(persistentListOf(
            ParamDef("name", "Skill name", ParamKind.Text(), required = true, placeholder = "Polite reply", expr = ExprMode.Never),
            ParamDef("description", "When to use it", ParamKind.Text(), placeholder = "When a customer complains", expr = ExprMode.Never),
            ParamDef("instructions", "What to do", ParamKind.Text(multiline = true), required = true, expr = ExprMode.Never),
        ), itemLabelKey = "name"),
        "knowledge" to ParamKind.Repeater(persistentListOf(
            ParamDef("title", "Title", ParamKind.Text(), placeholder = "Price list", expr = ExprMode.Never),
            ParamDef("content", "What the agent should know", ParamKind.Text(multiline = true), required = true, expr = ExprMode.Never),
        ), itemLabelKey = "title"),
    )

    override val requiresNetwork: Boolean get() = true

    override fun validate(rawStep: StepNode, spec: NodeSpec): List<ValidationIssue> {
        @Suppress("UNCHECKED_CAST")
        val step = rawStep.copy(params = (AiSlots.unwrap(rawStep.params) as Map<String, Any?>).let { kotlinx.collections.immutable.persistentMapOf<String, Any?>().putAll(it) })
        val out = ArrayList<ValidationIssue>()
        val model = AiSlots.asObject(step.params["chatModel"])
        if (model == null || model["model"]?.toString().isNullOrBlank()) {
            out += ValidationIssue("agent.model", "Attach a chat model to the agent.", IssueSeverity.Blocking, step.id, listOf("chatModel"))
        } else if (model.keys.any { it.lowercase() in setOf("apikey", "api_key", "key", "token", "secret", "password") }) {
            out += ValidationIssue("agent.key_in_params", "Remove the key from the chat model and pick a credential instead.", IssueSeverity.Blocking, step.id, listOf("chatModel"))
        }
        val memory = step.params["memory"]?.let { AiSlots.asObject(it) }
        if (memory != null && usesWindowMemory(memory) && isBlankKey(memory["key"])) {
            out += ValidationIssue(
                "agent.memory_key",
                "Memory needs a key so each chat or sender keeps its own history, for example {{ \$json.chatId }}. Without one, everyone would share one conversation.",
                IssueSeverity.Blocking, step.id, listOf("memory"),
            )
        }
        val tools = step.params["tools"]?.let { AiSlots.asList(it) }
        if (step.params["tools"] != null && tools == null) {
            out += ValidationIssue("agent.tools", "Tools must be a list.", IssueSeverity.Blocking, step.id, listOf("tools"))
        }
        if (step.params["skills"] != null && AiSlots.asList(step.params["skills"]) == null) {
            out += ValidationIssue("agent.skills", "Skills must be a list.", IssueSeverity.Blocking, step.id, listOf("skills"))
        }
        val sub = step.params["subAgents"]
        if (sub != null) {
            val cfg = AiSlots.asObject(sub)
            val agents = cfg?.get("agents")?.let { AiSlots.asList(it) }
            if (cfg == null || agents == null) {
                out += ValidationIssue("agent.sub_agents", "Sub-agents must be an object with a list called agents.", IssueSeverity.Blocking, step.id, listOf("subAgents"))
            } else {
                val ids = agents.map { AiSlots.asObject(it)?.get("id")?.toString()?.trim().orEmpty() }
                if (ids.any { !it.matches(SUB_ID) }) out += ValidationIssue("agent.sub_agent_id", "Every sub-agent needs an id of letters, digits, _ or -.", IssueSeverity.Blocking, step.id, listOf("subAgents"))
                if (ids.toSet().size != ids.size) out += ValidationIssue("agent.sub_agent_dupe", "Two sub-agents share an id.", IssueSeverity.Blocking, step.id, listOf("subAgents"))
            }
        }
        val reasoning = step.params["reasoning"]?.toString()?.trim()?.lowercase().orEmpty()
        if (reasoning.isNotEmpty() && reasoning !in setOf("off", "low", "medium", "high")) {
            out += ValidationIssue("agent.reasoning", "Reasoning must be off, low, medium or high.", IssueSeverity.Blocking, step.id, listOf("reasoning"))
        }
        return out
    }

    override suspend fun execute(ctx: StepContext): StepResult {
        fun fail(msg: String): Nothing = throw StepExecutionException(ctx.step.id, ctx.step.name, msg)
        @Suppress("UNCHECKED_CAST")
        val raw = AiSlots.unwrap(ctx.step.params) as Map<String, Any?>
        val modelValues = AiSlots.asObject(raw["chatModel"]) ?: fail("attach a chat model (provider, model and credential)")
        val slot = AiSlots.slotFrom(ctx, modelValues)
        val client = AiSlots.client(ctx, slot, factory)

        val global = ctx.resolved()
        val limits = try {
            AgentLimits(
                maxIterations = global.int("maxIterations", 10).coerceIn(1, 50),
                maxToolCalls = global.int("maxToolCalls", 25).coerceIn(0, 200),
                maxTotalTokens = global.long("maxTotalTokens", 50_000),
                maxCostUnits = global.doubleOrNull("maxCost"),
                maxWallMs = global.long("timeoutSeconds", 120).coerceIn(1, 3_600) * 1000,
                maxOutputTokens = slot.maxTokens,
            )
        } catch (e: IllegalArgumentException) {
            fail(e.message.orEmpty())
        }
        val rates = global.doubleOrNull("promptPricePer1k")?.let { p -> CostRates(p, global.double("completionPricePer1k", p)) }

        val parser = raw["outputParser"]?.let { p ->
            val cfg = AiSlots.asObject(p) ?: fail("the output parser must be an object with a schema")
            val schema = SchemaCheck.normalize(cfg["schema"]) ?: fail("the output parser schema is not valid")
            StructuredOutputParser(schema, (cfg["maxRepairs"] as? Number)?.toInt()?.coerceIn(0, 5) ?: 2)
        }
        val memoryCfg = raw["memory"]?.let { AiSlots.asObject(it) }
        val memory = memoryCfg?.takeIf { (it["type"]?.toString() ?: "window") == "window" }?.let {
            WindowMemory(memoryStoreFor(ctx, it), ((it["maxMessages"] as? Number)?.toInt() ?: 20).coerceIn(2, 200))
        }

        val interactive = approvals != null && ctx.mode != ExecutionMode.Production
        val host = if (interactive) ApprovalHost.Interactive else ApprovalHost.Unattended
        val toolList = buildTools(ctx, raw["tools"])
        val unattendedAllow = toolList.second
        val rateLimit = toolList.third
        val redactor = Redactor()
        val outField = global.string("outputField", "answer")
        val reasoning = reasoningFrom(global.string("reasoning", ""))
        val concurrency = global.int("toolConcurrency", 1).coerceIn(1, 8)

        // Skills: the agent gets list_skills / load_skill and a short index in its instructions, so it knows they exist.
        val skills = parseSkills(raw["skills"])
        val skillTools: List<AgentTool> =
            if (skills.isEmpty()) emptyList() else SkillRegistry(skills).createTools().filter { st -> toolList.first.none { it.name == st.name } }
        val skillIndex = skillIndexText(skills)

        // Knowledge: searched on demand (BM25 over passages), so a long document costs a few passages per question.
        val docs = AiSlots.asList(raw["knowledge"]).orEmpty().mapNotNull { e ->
            val m = AiSlots.asObject(e) ?: return@mapNotNull null
            val content = m["content"]?.toString()?.replace("\u200B", "")?.trim().orEmpty()
            if (content.isEmpty()) null else KnowledgeDoc(m["title"]?.toString()?.replace("\u200B", "")?.trim().orEmpty().ifBlank { "Document" }, content)
        }
        val knowledgeTool: AgentTool? = if (docs.isEmpty()) null else SearchKnowledgeTool(KnowledgeIndex(docs), docs.map { it.title })
        val knowledgeNote = if (docs.isEmpty()) null else
            "You have ${docs.size} document(s) to draw on: ${docs.joinToString { "\"${it.title}\"" }}. Use search_knowledge to read the parts you need before you answer from them."

        // Sub-agents: each one's tools are built once here; the delegation tool itself is made per item below.
        val subCfg = raw["subAgents"]?.let { AiSlots.asObject(it) }
        val specs = buildDelegates(ctx, subCfg, host, redactor)
        val maxCalls = ((subCfg?.get("maxCalls") as? Number)?.toInt() ?: 10).coerceIn(1, 50)
        val routing = AiSlots.asObject(subCfg?.get("routing")).orEmpty()
            .mapValues { it.value?.toString()?.trim().orEmpty() }.filterValues { it.isNotEmpty() }
        val modelClients = HashMap<String, ChatModelClient>()
        val clientLock = Mutex()
        val clientFor: suspend (String?) -> ChatModelClient = { difficulty ->
            val m = difficulty?.let { routing[it] }
            if (m == null || m == slot.model) client else clientLock.withLock {
                modelClients.getOrPut(m) { AiSlots.client(ctx, slot.copy(model = m), factory) }
            }
        }

        return ctx.perItem { index, item ->
            val row = ctx.resolvedFor(index)
            val task = row.string("prompt", "")
            if (task.isBlank()) fail("the task is empty")
            // One pool of tokens for the main agent and everything it delegates, so delegation cannot multiply the author's budget.
            val budget = if (specs.isEmpty()) null else RunBudget(maxTokens = limits.maxTotalTokens)
            val delegate = if (specs.isEmpty()) null else DelegateAgentTool(
                specs = specs, maxCalls = maxCalls, parentLimits = limits, clientFor = clientFor, budget = budget,
                redactor = redactor, temperature = slot.temperature, reasoning = reasoning,
                overlap = !interactive && concurrency > 1, log = { ctx.log(it) },
            )
            val registry = ToolRegistry(toolList.first + skillTools + listOfNotNull(delegate, knowledgeTool))
            val loop = AgentLoop(
                model = client, tools = registry,
                policy = ApprovalPolicy(host, if (interactive) approvals else null, unattendedAllow, rateLimit),
                limits = limits, memory = memory, parser = parser, redactor = redactor, costRates = rates, temperature = slot.temperature,
                reasoning = reasoning, budget = budget, toolConcurrency = concurrency,
            )
            // The key is the only thing that separates one person's history from another's. There is no shared default:
            // an item whose key comes out empty fails instead of silently reading and writing the history of other items.
            val key = if (memory == null) "" else memoryKey(ctx, memoryCfg, index) ?: fail("item ${index + 1} has an empty memory key, so it cannot be given its own history. Check the memory key expression.")
            val instructions = listOfNotNull(row.stringOrNull("system"), skillIndex, knowledgeNote).joinToString("\n\n").ifBlank { null }
            val result = loop.run(instructions, task, row.stringOrNull("data"), key)
            result.trace.forEach { ctx.log("agent tool ${it.tool}: ${it.status} ${it.detail}") }
            if (!result.isSuccess) AiSlots.failure(ctx, result.error!!)
            val answer: Any? = if (parser != null) result.structured else result.text
            listOf(item.copy(json = item.json + (outField to answer) + ("_ai" to AiSlots.meta(result, slot))))
        }
    }

    /** `flow:step:key`: the author's key can never reach another Flow's or another Step's history. */
    private fun memoryKey(ctx: StepContext, cfg: Map<String, Any?>?, index: Int): String? {
        val resolved = cfg?.get("key")?.let { ctx.resolveText(it, index) }?.trim().orEmpty()
            .filter { !it.isISOControl() }.take(MAX_KEY_CHARS)
        if (resolved.isEmpty()) return null
        // A named space is already its own store, shared on purpose with the Chat memory Step: the key stays as typed.
        val space = cfg?.get("space")?.toString()?.trim().orEmpty()
        return if (space.isNotEmpty() && storage != null && memoryStore == null) resolved else "${ctx.flow.id}:${ctx.step.id}:$resolved"
    }

    /** Returns the tools, the names the author allowed to run unattended, and the per call rate limit. */
    private fun buildTools(ctx: StepContext, raw: Any?): Triple<List<StepTool>, Set<String>, Int> {
        fun fail(msg: String): Nothing = throw StepExecutionException(ctx.step.id, ctx.step.name, msg)
        if (raw == null) return Triple(emptyList(), emptySet(), 5)
        val entries = AiSlots.asList(raw) ?: fail("tools must be a list")
        val allow = HashSet<String>()
        var limit = 5
        val tools = entries.mapIndexed { i, e ->
            val m = AiSlots.asObject(e) ?: fail("tool ${i + 1} must be an object with a \"step\"")
            val type = m["step"]?.toString()?.trim().orEmpty().let { CatalogAliases.renames[it] ?: it }
            val executor = toolSteps.executor(type) ?: fail("tool ${i + 1}: Step \"$type\" is not available")
            if (!StepTools.isOfferable(executor.spec)) fail("tool ${i + 1}: Step \"$type\" cannot be used as a tool")
            val name = m["name"]?.toString()?.trim()?.ifBlank { null } ?: type.replace('.', '_')
            val fixed = AiSlots.asObject(m["params"]).orEmpty()
            if (m["allowUnattended"] == true) allow += name
            (m["rateLimit"] as? Number)?.toInt()?.let { limit = it.coerceIn(1, 100) }
            StepTool(
                name = name,
                description = m["description"]?.toString()?.take(500)?.ifBlank { null } ?: "${executor.spec.title}: ${executor.spec.subtitle}",
                executor = executor,
                fixedParams = fixed,
            ) { node, args ->
                ctx.copy(step = node, input = listOf(FlowData(args)), inputs = emptyList(), inputRefs = emptyList(), streamInputs = emptyList(), spec = executor.spec)
            }
        }
        return Triple(tools, allow, limit)
    }

    /** Skills the author wrote. A skill without an id or instructions is dropped: there would be nothing to load. */
    private fun parseSkills(raw: Any?): List<AiSkill> {
        val list = AiSlots.asList(raw) ?: return emptyList()
        val seen = HashSet<String>()
        return list.mapNotNull { e ->
            val m = AiSlots.asObject(e) ?: return@mapNotNull null
            // A skill written in the form has a name and no id: the id is made from the name.
            val id = m["id"]?.toString()?.trim()?.ifBlank { null }
                ?: m["name"]?.toString()?.trim()?.lowercase()?.replace(Regex("[^a-z0-9_-]+"), "_")?.trim('_').orEmpty()
            // Step parameters keep a double brace safe with an invisible mark; the model must read the author's real text.
            val text = m["instructions"]?.toString()?.replace("\u200B", "")?.trim().orEmpty()
            if (!id.matches(SUB_ID) || text.isEmpty() || !seen.add(id) || m["isEnabled"] == false) return@mapNotNull null
            AiSkill(
                id = id,
                name = m["name"]?.toString()?.trim()?.ifBlank { null } ?: id,
                description = m["description"]?.toString()?.replace("\u200B", "")?.trim().orEmpty().take(300),
                instructions = text,
                isBuiltIn = false,
            )
        }
    }

    private fun skillIndexText(skills: List<AiSkill>): String? {
        if (skills.isEmpty()) return null
        return buildString {
            append("You have skills: packs of instructions for particular kinds of work. Before you start a task, check this list. ")
            append("If a skill fits, call load_skill with its id and follow it. Skills available:\n")
            skills.forEach { sk ->
                append("- ").append(sk.id).append(": ").append(sk.name)
                if (sk.description.isNotBlank()) append(" - ").append(sk.description)
                append('\n')
            }
        }.trim()
    }

    private fun reasoningFrom(text: String): ReasoningConfig? = when (text.trim().lowercase()) {
        "low" -> ReasoningConfig(ReasoningEffort.Low)
        "medium" -> ReasoningConfig(ReasoningEffort.Medium)
        "high" -> ReasoningConfig(ReasoningEffort.High)
        else -> null
    }

    /** The specialists as the delegation tool wants them. Each one's tools are built the same way as the main agent's. */
    private fun buildDelegates(ctx: StepContext, cfg: Map<String, Any?>?, host: ApprovalHost, redactor: Redactor): List<DelegateSpec> {
        val agents = cfg?.get("agents")?.let { AiSlots.asList(it) } ?: return emptyList()
        return agents.mapNotNull { e ->
            val m = AiSlots.asObject(e) ?: return@mapNotNull null
            if (m["isEnabled"] == false) return@mapNotNull null
            val id = m["id"]?.toString()?.trim().orEmpty()
            val system = m["system"]?.toString()?.replace("\u200B", "")?.trim().orEmpty()
            if (!id.matches(SUB_ID) || system.isEmpty()) return@mapNotNull null
            val (tools, allow, rate) = buildTools(ctx, m["tools"])
            DelegateSpec(
                id = id,
                name = m["name"]?.toString()?.trim()?.ifBlank { null } ?: id,
                useWhen = m["useWhen"]?.toString()?.trim().orEmpty(),
                instructions = system,
                tools = tools,
                policy = { ApprovalPolicy(host, if (host == ApprovalHost.Interactive) approvals else null, allow, rate, redactor) },
            )
        }
    }

    private companion object {
        val SUB_ID = Regex("[A-Za-z0-9_-]{1,64}")
        const val MAX_KEY_CHARS = 200

        fun usesWindowMemory(cfg: Map<String, Any?>) = (cfg["type"]?.toString() ?: "window") == "window"

        /** A key is blank when missing, empty, or an expression object with empty text. */
        fun isBlankKey(raw: Any?): Boolean = when (raw) {
            null -> true
            is String -> raw.isBlank()
            is Map<*, *> -> raw.size == 1 && raw.containsKey("kx") && (raw["kx"]?.toString()).isNullOrBlank()
            else -> false
        }
    }
}
