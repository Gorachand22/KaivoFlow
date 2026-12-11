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
import com.kaivoflow.core.ai.NoticeKind
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.RunBudget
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
        val start = base ?: Flow(id = newId(), name = "New Flow", createdAt = clock(), updatedAt = clock())
        val draft = FlowDraft(base, start, newId, clock)
        val extraTools = extraToolsProvider?.invoke(draft).orEmpty()

        var pendingQuestions: List<PlannerQuestion>? = null
        var pendingQuestionsIntro: String? = null
        val questionsTool = SubmitQuestionsTool { intro, qs ->
            pendingQuestions = qs
            pendingQuestionsIntro = intro
        }

        val baseTools = (FlowEditTools(draft, catalog, redactor, paramCheck).all + extraTools + skillRegistry.createTools() + questionsTool).distinctBy { it.name }

        val turnBudget = RunBudget(maxTokens = limits.maxTotalTokens * 2)
        val subAgentRunner = SubAgentRunner(
            model = model,
            catalog = catalog,
            redactor = redactor,
            parentLimits = limits,
            temperature = temperature,
            budget = turnBudget,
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
            // Workers delegated in the same turn run side by side; plain reads may overlap too. Edits never do.
            toolConcurrency = 3,
            // One token pool for every round of this turn, so continuing can never multiply the cost without bound.
            budget = turnBudget,
        )

        val directivesSection = if (userDirectives.isNotEmpty()) {
            "\n\nUSER DIRECTIVES & PREFERENCES:\n" + userDirectives.joinToString("\n") { "- $it" }
        } else ""

        val instructions = AssistantPrompt.instructions(catalog, skillRegistry.all()) + directivesSection

        var result = loop.run(instructions, prompt, AssistantPrompt.flowContext(base, redactor, latestRun), key, onEvent = onEvent)
        var totalUsage = result.usage
        val totalTrace = ArrayList<ToolTrace>(result.trace)
        fun problems() = openProblems(draft, base)
        fun snap() = ContinuationPolicy.snapshot(draft, problems().size)

        // Continuation: the same conversation goes on, with every earlier tool call and result still in it, for as long as each
        // round moves the draft forward. A round that changes nothing ends it (see ContinuationPolicy).
        var rounds = 0
        var roundStart = ContinuationPolicy.Snapshot(0, problems().size)
        while (pendingQuestions == null) {
            val now = snap()
            if (!ContinuationPolicy.shouldContinue(result, roundStart, now, rounds)) {
                if (ContinuationPolicy.ranOutOfSteps(result) && rounds < ContinuationPolicy.MAX_ROUNDS) {
                    onEvent?.invoke(AgentEvent.Notice(NoticeKind.Continue, "Stopped: the last round made no progress on the draft."))
                }
                break
            }
            rounds++
            roundStart = now
            onEvent?.invoke(AgentEvent.Notice(NoticeKind.Continue, "Continuing the build (round ${rounds + 1})..."))
            result = loop.run(
                instructions,
                "You reached the step limit of one round. Continue the same task from where you are. The draft as it is now is attached. " +
                    "Finish the remaining Steps, settings and connections, make check_flow list no problems, then give the final summary.",
                DraftReport.of(draft.flow), key, resume = result.transcript, onEvent = onEvent,
            )
            totalUsage += result.usage
            totalTrace.addAll(result.trace)
        }

        // Self-check: open problems go back to the same conversation as long as each round reduces them.
        if (draft.changed && pendingQuestions == null) {
            draft.autoFixConnections(catalog)
            var errors = problems()
            var attempts = 0
            while (errors.isNotEmpty() && attempts < MAX_REPAIR_ROUNDS) {
                attempts++
                onEvent?.invoke(AgentEvent.Notice(NoticeKind.Continue, "Checking the draft: ${errors.size} problem(s) left, asking the model to fix them."))
                val feedback = "The draft is not finished. These problems are still open:\n" + errors.joinToString("\n") { "- $it" } +
                    "\nFix every one with your edit tools (remove_step for duplicates, connect_steps for orphans, update_step_params for settings), run check_flow, then summarise."
                result = loop.run(instructions, feedback, DraftReport.of(draft.flow), key, resume = result.transcript, onEvent = onEvent)
                totalUsage += result.usage
                totalTrace.addAll(result.trace)
                draft.autoFixConnections(catalog)
                val next = problems()
                if (next.size >= errors.size) { errors = next; break } // no progress: stop asking
                errors = next
            }
        }

        if (pendingQuestions != null) {
            val intro = pendingQuestionsIntro?.takeIf { it.isNotBlank() }
                ?: result.text.takeIf { it.isNotBlank() }
                ?: "Please clarify your preferences below so I can configure the workflow:"
            return AssistantResult(
                text = intro,
                proposal = null,
                edits = draft.edits,
                trace = totalTrace,
                usage = totalUsage,
                failure = null,
                questions = pendingQuestions,
                questionsIntro = pendingQuestionsIntro,
            )
        }

        if (result.outcome != AgentOutcome.Completed && result.text.isBlank() && !draft.changed) {
            return AssistantResult("", null, draft.edits, totalTrace, totalUsage, result.error?.message ?: "The assistant could not answer.")
        }
        val baseShown = FlowProposalParser.visibleText(result.text).ifBlank { if (draft.changed) "Here is the proposed change." else "" }
        val withDiagram = if (draft.changed && !baseShown.contains("```mermaid") && draft.flow.steps.isNotEmpty()) {
            "$baseShown\n\n${MermaidWorkflowCodec.toMermaid(draft.flow, catalog)}"
        } else {
            baseShown
        }
        // Never present an unfinished draft as done: whatever the shape check still finds is said plainly under the answer.
        val open = if (draft.changed) FlowStructure.check(draft.flow) else emptyList()
        val shown = if (open.isEmpty()) withDiagram else withDiagram + "\n\n⚠ This draft is not finished:\n" + open.joinToString("\n") { "- ${it.message}" }
        val proposal: ProposalCheck? = when {
            draft.changed -> {
                draft.autoFixConnections(catalog)
                val errors = FlowProposalValidator.validate(draft.flow, draft.original ?: base, catalog)
                if (errors.isEmpty()) ProposalCheck(draft.flow, emptyList(), draftWarnings(draft.flow)) else ProposalCheck(null, errors, emptyList())
            }
            else -> FlowProposalParser.parse(result.text, draft.original ?: base, catalog, newId, clock())
        }
        val warn = if (!result.isSuccess) "The assistant stopped early: ${result.error?.message}" else null
        return AssistantResult(
            text = shown,
            proposal = proposal,
            edits = draft.edits,
            trace = totalTrace,
            usage = totalUsage,
            failure = if (warn != null && proposal == null) warn else null,
            questions = pendingQuestions,
            questionsIntro = pendingQuestionsIntro,
        )
    }

    private companion object { const val MAX_REPAIR_ROUNDS = 4 }

    private fun draftWarnings(flow: Flow): List<String> = FlowStructure.check(flow).map { it.message }

    /** What still stops the draft from being a finished Flow: the app's hard errors and the shape problems. Both go back to the model. */
    private fun openProblems(draft: FlowDraft, base: Flow?): List<String> =
        FlowProposalValidator.validate(draft.flow, base, catalog) + FlowStructure.check(draft.flow).map { it.message }
}
