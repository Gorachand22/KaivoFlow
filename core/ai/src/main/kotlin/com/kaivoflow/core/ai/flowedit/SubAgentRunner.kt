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
import com.kaivoflow.core.ai.WindowMemory
import java.util.UUID

/**
 * Executes a delegated child subagent in an isolated context.
 *
 * Key safety properties (derived from reference desktop standard):
 * 1. Tool Isolation: 'delegate_subagent' is strictly blocked from child toolsets to prevent infinite recursion.
 * 2. Memory Isolation: The subagent has its own private working memory, avoiding context bloat in the coordinator.
 * 3. Error Containment: Any failure within a child subagent returns a status='failed' result rather than throwing,
 *    so one failed subtask never aborts the parent coordinator's run.
 * 4. Resource Bounding: Child subagents operate under tighter iteration and tool call limits.
 */
class SubAgentRunner(
    private val model: ChatModelClient,
    private val catalog: AssistantCatalog,
    private val redactor: Redactor = Redactor(),
    private val parentLimits: AgentLimits = AgentLimits(),
    private val temperature: Double = 0.2,
) {
    companion object {
        /** Tools strictly blocked from child subagents. */
        val BLOCKED_CHILD_TOOLS = setOf("delegate_subagent")
    }

    /**
     * Filters available tools for the child subagent based on the subagent's specification
     * and safety blocklist.
     */
    fun filterChildTools(spec: SubAgentSpec, parentTools: List<AgentTool>): List<AgentTool> {
        val allowedNames = spec.allowedToolNames
        return parentTools.filter { tool ->
            // Never allow recursive delegation
            !BLOCKED_CHILD_TOOLS.contains(tool.name) &&
                (allowedNames == null || allowedNames.contains(tool.name))
        }
    }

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
        val childToolRegistry = ToolRegistry(childTools)

        val childLimits = AgentLimits(
            maxIterations = parentLimits.maxIterations.coerceAtMost(12),
            maxToolCalls = parentLimits.maxToolCalls.coerceAtMost(30),
            maxTotalTokens = parentLimits.maxTotalTokens.coerceAtMost(60_000),
            maxWallMs = parentLimits.maxWallMs.coerceAtMost(90_000),
            maxOutputTokens = 3_072,
        )

        val childStore = InMemoryStore()
        val childMemory = WindowMemory(childStore, maxMessages = 10, redactor = redactor)
        val memoryKey = "subagent_${spec.id}_${UUID.randomUUID()}"

        val childLoop = AgentLoop(
            model = model,
            tools = childToolRegistry,
            policy = ApprovalPolicy(ApprovalHost.Interactive, null, redactor = redactor),
            limits = childLimits,
            memory = childMemory,
            redactor = redactor,
            temperature = temperature,
        )

        val childInstructions = buildString {
            appendLine(spec.systemPrompt(catalog))
            appendLine()
            appendLine("=== DELEGATED SUBTASK ===")
            appendLine("TASK NAME: $taskName")
            appendLine("GOAL: $goal")
            if (!context.isNullOrBlank()) {
                appendLine("CONTEXT & CONSTRAINTS:\n$context")
            }
            if (!expectedOutput.isNullOrBlank()) {
                appendLine("EXPECTED OUTPUT SHAPE:\n$expectedOutput")
            }
            appendLine()
            appendLine("Execute your delegated task independently using your available tools. Return a concise, self-contained summary to your parent coordinator.")
        }

        val editsBefore = draft.editCount()
        val startedAt = System.currentTimeMillis()

        onChildEvent?.invoke(
            AgentEvent.SubAgentStarted(
                taskName = taskName,
                subAgentId = spec.id,
                goal = goal,
                startedAtMs = startedAt,
            ),
        )

        val childEventRelay: suspend (AgentEvent) -> Unit = { childEv ->
            when (childEv) {
                is AgentEvent.ToolRunning -> {
                    onChildEvent?.invoke(
                        AgentEvent.SubAgentProgress(
                            taskName = taskName,
                            subAgentId = spec.id,
                            activity = "Running ${childEv.name}...",
                        ),
                    )
                }
                is AgentEvent.ToolFinished -> {
                    onChildEvent?.invoke(
                        AgentEvent.SubAgentProgress(
                            taskName = taskName,
                            subAgentId = spec.id,
                            activity = "${childEv.name} finished (${childEv.durationMs}ms)",
                        ),
                    )
                }
                // Note: Child subagent internal ThinkingDelta is intentionally NOT relayed
                // to parent turn state to maintain strict token context and thought isolation,
                // matching the reference standard multi-agent architecture.
                else -> Unit
            }
        }

        return try {
            val res = childLoop.run(
                instructions = childInstructions,
                task = "Accomplish delegated task '$taskName': $goal",
                untrustedData = AssistantPrompt.flowContext(draft.flow, redactor),
                memoryKey = memoryKey,
                onEvent = childEventRelay,
            )

            val editsAfter = draft.editCount()
            val editsApplied = (editsAfter - editsBefore).coerceAtLeast(0)
            val durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)

            val outcome = if (res.outcome == AgentOutcome.Completed || res.text.isNotBlank()) {
                SubAgentOutcome(
                    status = "completed",
                    taskName = taskName,
                    subAgentId = spec.id,
                    answer = res.text.ifBlank { "Task completed with $editsApplied edits applied." },
                    editsApplied = editsApplied,
                )
            } else {
                SubAgentOutcome(
                    status = "failed",
                    taskName = taskName,
                    subAgentId = spec.id,
                    answer = res.text,
                    editsApplied = editsApplied,
                    error = res.error?.message ?: "Subagent stopped early with outcome: ${res.outcome}",
                )
            }

            onChildEvent?.invoke(
                AgentEvent.SubAgentCompleted(
                    taskName = taskName,
                    subAgentId = spec.id,
                    status = outcome.status,
                    durationMs = durationMs,
                    editsApplied = outcome.editsApplied,
                    error = outcome.error,
                ),
            )
            outcome
        } catch (e: Exception) {
            val editsAfter = draft.editCount()
            val editsApplied = (editsAfter - editsBefore).coerceAtLeast(0)
            val durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
            val safeErr = redactor.redact(e.message ?: e::class.java.simpleName)

            val outcome = SubAgentOutcome(
                status = "failed",
                taskName = taskName,
                subAgentId = spec.id,
                answer = "",
                editsApplied = editsApplied,
                error = safeErr,
            )

            onChildEvent?.invoke(
                AgentEvent.SubAgentCompleted(
                    taskName = taskName,
                    subAgentId = spec.id,
                    status = "failed",
                    durationMs = durationMs,
                    editsApplied = editsApplied,
                    error = safeErr,
                ),
            )
            outcome
        }
    }
}
