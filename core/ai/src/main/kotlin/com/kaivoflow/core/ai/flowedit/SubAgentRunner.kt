package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.AgentEvent
import com.kaivoflow.core.ai.AgentLimits
import com.kaivoflow.core.ai.AgentLoop
import com.kaivoflow.core.ai.AgentOutcome
import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.ApprovalHost
import com.kaivoflow.core.ai.ApprovalPolicy
import com.kaivoflow.core.ai.ChatModelClient
import com.kaivoflow.core.ai.InMemoryStore
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.ToolRegistry
import com.kaivoflow.core.ai.SubAgentPhase
import com.kaivoflow.core.ai.WindowMemory
import java.util.UUID

/**
 * Runs one delegated task as a worker with the same abilities as the coordinator.
 *
 *  - Same tools. The worker gets every tool the coordinator has, so it can look at the Flow, edit it, run the checks and test a
 *    Step in the sandbox. Only two are withheld: `delegate_subagent` (no delegating in circles) and `submit_questions` (only the
 *    coordinator talks to the person).
 *  - Same limits and the same continuation. It gets the coordinator's step, tool call and token limits, and when it runs out of
 *    steps while its work is still moving it is asked to carry on, exactly like the coordinator. A task is never dropped at
 *    step 12 because a number said so.
 *  - Its own memory. The worker starts with an empty history that exists only for this task, and what it read and tried never
 *    flows back. The coordinator receives one short report plus the exact state of the draft, so its context stays small and it
 *    never plans on a draft that changed underneath it.
 *  - Contained failure. A worker that fails reports `failed` with what it did; it never throws into the coordinator's turn.
 */
class SubAgentRunner(
    private val model: ChatModelClient,
    private val catalog: AssistantCatalog,
    private val redactor: Redactor = Redactor(),
    private val parentLimits: AgentLimits = AgentLimits(),
    private val temperature: Double = 0.2,
    /** The coordinator's token pool; workers draw from it, so delegating cannot multiply the turn's cost. */
    private val budget: com.kaivoflow.core.ai.RunBudget? = null,
) {
    companion object {
        /** Tools a worker never gets: it must not delegate in circles, and only the coordinator asks the person questions. */
        val BLOCKED_CHILD_TOOLS = setOf("delegate_subagent", "submit_questions")

        /** A worker may use its coordinator's working time, but one run of it stays bounded. */
        const val MAX_WORKER_WALL_MS = 150_000L

        /** How much of a worker thought or tool result the screen gets; the rest stays with the worker. */
        private const val THOUGHT_CHARS = 600
        private const val THOUGHT_BUFFER = 4_000
    }

    /** The tools a worker gets: all of the coordinator's, minus [BLOCKED_CHILD_TOOLS], narrowed only when a spec asks for it. */
    fun filterChildTools(spec: SubAgentSpec, parentTools: List<AgentTool>): List<AgentTool> {
        val allowedNames = spec.allowedToolNames
        return parentTools.filter { tool ->
            !BLOCKED_CHILD_TOOLS.contains(tool.name) && (allowedNames == null || allowedNames.contains(tool.name))
        }
    }

    /** Longest time one delegation may take in total, including continuations. The coordinator's tool timeout follows it. */
    val maxTotalMs: Long get() = 4 * workerLimits().maxWallMs + 10_000L

    private fun workerLimits(): AgentLimits = parentLimits.copy(maxWallMs = parentLimits.maxWallMs.coerceAtMost(MAX_WORKER_WALL_MS))

    suspend fun runSubAgent(
        spec: SubAgentSpec,
        taskName: String,
        goal: String,
        context: String?,
        expectedOutput: String?,
        draft: FlowDraft,
        availableTools: List<AgentTool>,
        onChildEvent: (suspend (AgentEvent) -> Unit)? = null,
    ): SubAgentOutcome {
        val childTools = filterChildTools(spec, availableTools)
        val limits = workerLimits()

        val childStore = InMemoryStore()
        val childMemory = WindowMemory(childStore, maxMessages = 10, redactor = redactor)
        val memoryKey = "subagent_${spec.id}_${UUID.randomUUID()}"

        val childLoop = AgentLoop(
            model = model,
            tools = ToolRegistry(childTools),
            policy = ApprovalPolicy(ApprovalHost.Interactive, null, redactor = redactor),
            limits = limits,
            memory = childMemory,
            redactor = redactor,
            temperature = temperature,
            budget = budget,
        )

        val childInstructions = buildString {
            appendLine(spec.systemPrompt(catalog))
            appendLine()
            appendLine("=== DELEGATED SUBTASK ===")
            appendLine("TASK NAME: $taskName")
            appendLine("GOAL: $goal")
            if (!context.isNullOrBlank()) appendLine("CONTEXT & CONSTRAINTS:\n$context")
            if (!expectedOutput.isNullOrBlank()) appendLine("EXPECTED OUTPUT SHAPE:\n$expectedOutput")
            appendLine()
            appendLine("You work on the same draft as your coordinator and have the same tools. Start by reading the draft with get_flow_overview: it may already hold part of this work, so never add something that exists. Finish the task, run check_flow and make sure it lists no problems, then reply with a short, self-contained report of what you did.")
        }

        val editsBefore = draft.editCount()
        val startedAt = System.currentTimeMillis()
        onChildEvent?.invoke(AgentEvent.SubAgentStarted(taskName = taskName, subAgentId = spec.id, goal = goal, startedAtMs = startedAt))

        // The worker's tool calls and a short form of its thinking go to the screen only (the coordinator's context never
        // sees them), so the person can watch every worker the way they watch the main agent.
        val thought = StringBuilder()
        val relay: suspend (AgentEvent) -> Unit = { ev ->
            when (ev) {
                is AgentEvent.ToolRunning -> onChildEvent?.invoke(
                    AgentEvent.SubAgentProgress(taskName, spec.id, "Running ${ev.name}...", SubAgentPhase.ToolStarted, ev.name),
                )
                is AgentEvent.ToolFinished -> {
                    val ok = ev.status == com.kaivoflow.core.ai.ToolStatus.Ok
                    onChildEvent?.invoke(
                        AgentEvent.SubAgentProgress(
                            taskName, spec.id,
                            if (ok) "${ev.name} finished (${ev.durationMs}ms)" else "${ev.name} failed",
                            if (ok) SubAgentPhase.ToolOk else SubAgentPhase.ToolFailed,
                            ev.name, ev.durationMs, ev.preview.take(THOUGHT_CHARS).ifBlank { null },
                        ),
                    )
                }
                is AgentEvent.ThinkingDelta -> if (thought.length < THOUGHT_BUFFER) thought.append(ev.text)
                is AgentEvent.StepFinished -> {
                    val text = thought.toString().trim()
                    thought.clear()
                    if (text.isNotEmpty()) {
                        onChildEvent?.invoke(
                            AgentEvent.SubAgentProgress(taskName, spec.id, "Thinking", SubAgentPhase.Thought, text = text.take(THOUGHT_CHARS)),
                        )
                    }
                }
                else -> Unit
            }
        }

        fun edits() = (draft.editCount() - editsBefore).coerceAtLeast(0)
        return try {
            var res = childLoop.run(
                instructions = childInstructions,
                task = "Accomplish delegated task '$taskName': $goal",
                untrustedData = AssistantPrompt.flowContext(draft.flow, redactor),
                memoryKey = memoryKey,
                onEvent = relay,
            )
            var answer = res.text
            // Same rule as the coordinator: carry on while each round moves the draft, with the full tool context kept.
            var rounds = 0
            var roundStart = ContinuationPolicy.Snapshot(0, Int.MAX_VALUE)
            val startedAtMs = System.currentTimeMillis()
            while (System.currentTimeMillis() - startedAtMs < maxTotalMs - limits.maxWallMs) {
                val now = ContinuationPolicy.Snapshot(draft.edits.count { it.ok }, FlowStructure.check(draft.flow).size)
                if (!ContinuationPolicy.shouldContinue(res, roundStart, now, rounds) || edits() == 0) break
                rounds++
                roundStart = now
                onChildEvent?.invoke(AgentEvent.SubAgentProgress(taskName, spec.id, "Continuing (round ${rounds + 1})..."))
                res = childLoop.run(
                    instructions = childInstructions,
                    task = "Continue the delegated task '$taskName'. You reached the step limit of one round. The draft as it is now is attached. " +
                        "Finish what is left, make check_flow list no problems, then report.",
                    untrustedData = DraftReport.of(draft.flow),
                    memoryKey = memoryKey,
                    resume = res.transcript,
                    onEvent = relay,
                )
                if (res.text.isNotBlank()) answer = res.text
            }

            val applied = edits()
            val durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
            val completed = res.outcome == AgentOutcome.Completed
            val outcome = if (completed || answer.isNotBlank()) {
                SubAgentOutcome(
                    status = "completed", taskName = taskName, subAgentId = spec.id,
                    answer = answer.ifBlank { "Task completed with $applied edits applied." },
                    editsApplied = applied,
                    error = if (completed) null else "Stopped early (${res.error?.message ?: res.outcome.name}); the answer above is what it had so far.",
                    draftReport = DraftReport.of(draft.flow),
                )
            } else {
                SubAgentOutcome(
                    status = "failed", taskName = taskName, subAgentId = spec.id, answer = answer, editsApplied = applied,
                    error = res.error?.message ?: "Subagent stopped early with outcome: ${res.outcome}",
                    draftReport = DraftReport.of(draft.flow),
                )
            }
            onChildEvent?.invoke(AgentEvent.SubAgentCompleted(taskName, spec.id, outcome.status, durationMs, outcome.editsApplied, outcome.error))
            outcome
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val safeErr = redactor.redact(e.message ?: e::class.java.simpleName)
            val outcome = SubAgentOutcome(
                status = "failed", taskName = taskName, subAgentId = spec.id, answer = "", editsApplied = edits(), error = safeErr,
                draftReport = DraftReport.of(draft.flow),
            )
            onChildEvent?.invoke(AgentEvent.SubAgentCompleted(taskName, spec.id, "failed", (System.currentTimeMillis() - startedAt).coerceAtLeast(1L), outcome.editsApplied, safeErr))
            outcome
        }
    }
}
