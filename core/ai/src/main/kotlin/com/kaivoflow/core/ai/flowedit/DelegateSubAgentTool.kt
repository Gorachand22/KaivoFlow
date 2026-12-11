package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.AgentEvent
import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.ToolOutcome
import com.kaivoflow.core.ai.ToolRisk

/**
 * Tool allowing the Coordinator agent to delegate focused subtasks to specialist subagents.
 *
 * Implements the delegation tool contract:
 * - 'subAgentId': 'architecture_designer', 'code_generator', 'flow_debugger', or 'inline'
 * - 'taskName': short human-readable identifier
 * - 'goal': concrete target to achieve
 * - 'context': constraints, schemas, prior steps
 * - 'expectedOutput': expected answer shape
 * - 'difficulty': 'low', 'medium', 'high'
 */
class DelegateSubAgentTool(
    private val registry: SubAgentRegistry,
    private val runner: SubAgentRunner,
    private val draft: FlowDraft,
    private val toolsProvider: () -> List<AgentTool>,
    private val redactor: Redactor = Redactor(),
    private val onChildEvent: (suspend (AgentEvent) -> Unit)? = null,
) : AgentTool {

    override val name: String = "delegate_subagent"

    override val description: String =
        "Delegates a bounded, self-contained subtask to a focused child subagent that runs in an isolated context and returns a concise final synthesis. " +
            "Specialist IDs: 'architecture_designer' (workflow topology, branching, Mermaid), 'code_generator' (JS code & {{ \$json... }} expressions), 'flow_debugger' (execution failure diagnostics), 'inline' (general reasoning). " +
            "A worker has the same tools as you, works on the same draft with its own short-lived memory, and gives back a short report plus the exact state of the draft. " +
            "Give each worker a separate part of the job: two workers must not build the same Step. Read the draft state in the report before you continue."

    override val risk: ToolRisk = ToolRisk.WriteDraft

    /** A worker may take several minutes of its own; the coordinator must not cut it off after the usual 30 seconds. */
    override val timeoutMs: Long? get() = runner.maxTotalMs

    /** The coordinator's clock stops while a worker works: the worker has its own limits. */
    override val pausesRunClock: Boolean get() = true

    /** Workers may run side by side (a swarm). Every edit to the draft is serialized, so they cannot corrupt it. */
    override val parallelSafe: Boolean get() = true

    override val parameters: Map<String, Any?> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "subAgentId" to mapOf(
                "type" to "string",
                "description" to "Required. ID of the specialist subagent: 'architecture_designer', 'code_generator', 'flow_debugger', or 'inline'.",
            ),
            "taskName" to mapOf(
                "type" to "string",
                "description" to "Required. Short human-readable identifier, e.g. 'design_branching', 'write_transform_script', 'diagnose_401'.",
            ),
            "goal" to mapOf(
                "type" to "string",
                "description" to "Required. The concrete goal the child subagent must accomplish.",
            ),
            "context" to mapOf(
                "type" to "string",
                "description" to "Optional. Background, input schemas, prior steps, or error traces that the child needs.",
            ),
            "expectedOutput" to mapOf(
                "type" to "string",
                "description" to "Optional. The expected shape or contents of the answer.",
            ),
            "difficulty" to mapOf(
                "type" to "string",
                "enum" to listOf("low", "medium", "high"),
                "description" to "Optional difficulty estimate ('low', 'medium', 'high').",
            ),
        ),
        "required" to listOf("subAgentId", "taskName", "goal"),
        "additionalProperties" to false,
    )

    override suspend fun execute(arguments: Map<String, Any?>): ToolOutcome {
        val subAgentId = arguments["subAgentId"]?.toString().orEmpty().trim().lowercase()
        val taskName = arguments["taskName"]?.toString().orEmpty().trim().ifBlank { "subtask" }
        val goal = arguments["goal"]?.toString().orEmpty().trim()
        val context = arguments["context"]?.toString()?.ifBlank { null }
        val expectedOutput = arguments["expectedOutput"]?.toString()?.ifBlank { null }

        if (goal.isBlank()) {
            return ToolOutcome(
                text = "Error: 'goal' is required for delegate_subagent.",
                isError = true,
            )
        }

        val spec = registry.find(subAgentId)
            ?: registry.find("inline")
            ?: return ToolOutcome(
                text = "Error: Unknown subagent ID '$subAgentId'. Available subagents: ${registry.all().joinToString { it.id }}",
                isError = true,
            )

        val outcome = runner.runSubAgent(
            spec = spec,
            taskName = taskName,
            goal = goal,
            context = context,
            expectedOutput = expectedOutput,
            draft = draft,
            availableTools = toolsProvider(),
            onChildEvent = onChildEvent,
        )

        val formatted = redactor.redact(outcome.formatForParent())
        return ToolOutcome(
            text = formatted,
            isError = outcome.status == "failed",
        )
    }
}
