package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.AgentEvent
import com.kaivoflow.core.ai.AgentLimits
import com.kaivoflow.core.ai.AgentLoop
import com.kaivoflow.core.ai.AgentOutcome
import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.ApprovalCallback
import com.kaivoflow.core.ai.ApprovalHost
import com.kaivoflow.core.ai.ApprovalPolicy
import com.kaivoflow.core.ai.ChatMessage
import com.kaivoflow.core.ai.ChatModelClient
import com.kaivoflow.core.ai.ConversationCompactor
import com.kaivoflow.core.ai.InMemoryStore
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.ToolRegistry
import com.kaivoflow.core.ai.ToolTrace
import com.kaivoflow.core.ai.Usage
import com.kaivoflow.core.ai.WindowMemory
import com.kaivoflow.core.ai.skills.SkillRegistry
import com.kaivoflow.core.model.Flow

data class AssistantResult(
    /** What the chat shows, without any fenced block. */
    val text: String,
    /** A Flow the person may apply, or null. Never saved by this class. */
    val proposal: ProposalCheck?,
    val edits: List<DraftEdit>,
    val trace: List<ToolTrace>,
    val usage: Usage,
    /** Null on success; else a safe message (keys are already redacted). */
    val failure: String?,
    /** Clarifying questions asked by the planner/agent when the user request is ambiguous. */
    val questions: List<PlannerQuestion>? = null,
    val questionsIntro: String? = null,
)

/**
 * One chat turn of the Ask AI assistant: the agent loop with the draft-edit tools over a private copy of the
 * open Flow. It returns the proposal and never writes anywhere; there is no repository in reach.
 */
class AssistantTurn(
    private val model: ChatModelClient,
    private val catalog: AssistantCatalog,
    private val approvals: ApprovalCallback? = null,
    private val redactor: Redactor = Redactor(),
    private val limits: AgentLimits = AgentLimits(maxIterations = 15, maxToolCalls = 40, maxTotalTokens = 200_000, maxWallMs = 180_000, maxOutputTokens = 4_096),
    private val paramCheck: (String, Map<String, Any?>) -> List<String> = { _, _ -> emptyList() },
    private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val extraToolsProvider: ((FlowDraft) -> List<AgentTool>)? = null,
    private val userDirectives: List<String> = emptyList(),
    private val temperature: Double = 0.2,
    private val skillRegistry: SkillRegistry = SkillRegistry(),
    private val subAgentRegistry: SubAgentRegistry = SubAgentRegistry.defaultRegistry(),
    private val episodicStore: com.kaivoflow.core.ai.memory.EpisodicMemoryStore = com.kaivoflow.core.ai.memory.InMemoryEpisodicMemoryStore(),
) {
    /**
     * [history] is the earlier conversation as plain text turns, oldest first. [onEvent] receives the loop's real events
     * (a self-correction round is a second run, so it can see `RunStarted` and `Done` more than once).
     */
    suspend fun run(
        prompt: String,
        base: Flow?,
        history: List<ChatMessage>,
        latestRun: com.kaivoflow.core.model.RunRecord? = null,
        onEvent: (suspend (AgentEvent) -> Unit)? = null,
    ): AssistantResult {
        val intent = AiTriageClassifier.classify(prompt)
        if (intent == PromptIntent.Greeting && base == null && history.isEmpty()) {
            return AssistantResult(
                text = "Hello! I am your visual automation assistant. Tell me what workflow you would like to build (for example: *\"Alert me when battery drops below 20%\"* or *\"Show a notification when a webhook triggers\"*), or ask any question about steps and expressions.",
                proposal = null,
                edits = emptyList(),
                trace = emptyList(),
                usage = Usage(),
                failure = null,
            )
        }

        val start = base ?: Flow(id = newId(), name = "New Flow", createdAt = clock(), updatedAt = clock())
        val draft = FlowDraft(base, start, newId, clock)
        val extraTools = extraToolsProvider?.invoke(draft).orEmpty()
        val memoryTools = com.kaivoflow.core.ai.memory.RecallMemoryTools(episodicStore, redactor).all

        var pendingQuestions: List<PlannerQuestion>? = null
        var pendingQuestionsIntro: String? = null
        val questionsTool = SubmitQuestionsTool { intro, qs ->
            pendingQuestions = qs
            pendingQuestionsIntro = intro
        }

        val baseTools = (FlowEditTools(draft, catalog, redactor, paramCheck).all + extraTools + skillRegistry.createTools() + memoryTools + questionsTool).distinctBy { it.name }

        val subAgentRunner = SubAgentRunner(
            model = model,
            catalog = catalog,
            redactor = redactor,
            parentLimits = limits,
            temperature = temperature,
        )
        val delegateTool = DelegateSubAgentTool(
            registry = subAgentRegistry,
            runner = subAgentRunner,
            draft = draft,
            toolsProvider = { baseTools },
            redactor = redactor,
            onChildEvent = onEvent,
        )
        val tools = (baseTools + delegateTool).distinctBy { it.name }
        val store = InMemoryStore()
        val memory = WindowMemory(store, maxMessages = 16, redactor = redactor)
        val key = "assistant"
        val compactedHistory = ConversationCompactor.compact(history, keepRecent = 8)
        store.write(key, compactedHistory)

        val loop = AgentLoop(
            model = model,
            tools = ToolRegistry(tools),
            policy = ApprovalPolicy(ApprovalHost.Interactive, approvals, redactor = redactor),
            limits = limits,
            memory = memory,
            redactor = redactor,
            temperature = temperature,
        )

        val directivesSection = if (userDirectives.isNotEmpty()) {
            "\n\nUSER DIRECTIVES & PREFERENCES:\n" + userDirectives.joinToString("\n") { "- $it" }
        } else ""

        val instructions = (if (intent == PromptIntent.Knowledge) {
            "${AssistantPrompt.instructions(catalog)}\n\nNOTE: The user is asking a conceptual, explanatory, or diagnostic question. Answer clearly and informatively in plain language. Do not make unwanted workflow edits unless the user explicitly requested them."
        } else {
            AssistantPrompt.instructions(catalog)
        }) + directivesSection

        var result = loop.run(instructions, prompt, AssistantPrompt.flowContext(base, redactor, latestRun), key, onEvent)

        // Self-Healing Validation Loop:
        // If the draft was modified but has schema/validation errors, give the LLM structured feedback to self-heal
        if (draft.changed) {
            var errors = FlowProposalValidator.validate(draft.flow, base, catalog)
            var attempts = 0
            while (errors.isNotEmpty() && attempts < 2) {
                attempts++
                val feedback = "Self-Correction Required: The proposed workflow draft has validation errors:\n" +
                    errors.joinToString("\n") { "- $it" } +
                    "\nPlease use your edit tools (update_step_params, connect_steps, add_step) to resolve these errors."
                result = loop.run(instructions, feedback, AssistantPrompt.flowContext(draft.flow, redactor, latestRun), key, onEvent)
                errors = FlowProposalValidator.validate(draft.flow, base, catalog)
            }
        }

        if (result.outcome != AgentOutcome.Completed && result.text.isBlank() && !draft.changed) {
            return AssistantResult("", null, draft.edits, result.trace, result.usage, result.error?.message ?: "The assistant could not answer.")
        }
        val baseShown = FlowProposalParser.visibleText(result.text).ifBlank { if (draft.changed) "Here is the proposed change." else "" }
        val shown = if (draft.changed && !baseShown.contains("```mermaid") && draft.flow.steps.isNotEmpty()) {
            "$baseShown\n\n${MermaidWorkflowCodec.toMermaid(draft.flow, catalog)}"
        } else {
            baseShown
        }
        val proposal: ProposalCheck? = when {
            draft.changed -> {
                val errors = FlowProposalValidator.validate(draft.flow, base, catalog)
                if (errors.isEmpty()) ProposalCheck(draft.flow, emptyList(), draftWarnings(draft.flow)) else ProposalCheck(null, errors, emptyList())
            }
            else -> FlowProposalParser.parse(result.text, base, catalog, newId, clock())
        }
        val warn = if (!result.isSuccess) "The assistant stopped early: ${result.error?.message}" else null
        return AssistantResult(
            text = shown,
            proposal = proposal,
            edits = draft.edits,
            trace = result.trace,
            usage = result.usage,
            failure = if (warn != null && proposal == null) warn else null,
            questions = pendingQuestions,
            questionsIntro = pendingQuestionsIntro,
        )
    }

    private fun draftWarnings(flow: Flow): List<String> = buildList {
        if (flow.steps.none { it.isTrigger }) add("The Flow has no Trigger, so it can only be started by hand.")
        flow.steps.filter { !it.isTrigger && flow.streams.none { s -> s.toStepId == it.id } && flow.steps.size > 1 }.forEach { add("\"${it.name}\" has no input connection.") }
    }
}
