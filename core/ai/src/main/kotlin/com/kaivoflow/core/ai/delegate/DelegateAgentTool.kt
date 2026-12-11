package com.kaivoflow.core.ai.delegate

import com.kaivoflow.core.ai.AgentLimits
import com.kaivoflow.core.ai.AgentLoop
import com.kaivoflow.core.ai.AgentOutcome
import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.ApprovalPolicy
import com.kaivoflow.core.ai.ChatModelClient
import com.kaivoflow.core.ai.ReasoningConfig
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.RunBudget
import com.kaivoflow.core.ai.ToolOutcome
import com.kaivoflow.core.ai.ToolRegistry
import com.kaivoflow.core.ai.ToolRisk
import java.util.concurrent.atomic.AtomicInteger

/**
 * One specialist the main agent may hand a task to. [tools] are already built and already bound to the author's locked
 * parameters; [policy] decides, per delegated run, what that specialist may do without asking.
 */
class DelegateSpec(
    val id: String,
    val name: String,
    val useWhen: String,
    val instructions: String,
    val tools: List<AgentTool> = emptyList(),
    val policy: () -> ApprovalPolicy,
)

/**
 * Sub-agent delegation for a running agent (the counterpart of n8n's "AI Agent Tool", built for a phone).
 *
 * The main agent calls `delegate_to_agent` with a goal. A child [AgentLoop] runs it with its own instructions, its own tools
 * and an empty history, so the main agent's context does not grow with the child's work, and gives back one short answer.
 *
 * Rules that make it safe to run unattended:
 *  - a child never gets this tool, so agents cannot delegate in circles or without end;
 *  - a child is bounded tighter than its parent and draws from the same token [budget], so delegation cannot multiply the
 *    spend the author set;
 *  - [maxCalls] caps how many tasks the main agent may delegate in one run;
 *  - the context text the main agent hands over is fenced as untrusted data in the child, because it was written by a model
 *    that may have read hostile text;
 *  - a failing child comes back as a tool error the main agent can read and work around, never as a crash.
 *
 * [clientFor] turns a difficulty ("low", "medium", "high" or null) into the model client for that task, so a cheap model can
 * take easy tasks. It must never throw for an unknown difficulty; it returns the default client instead.
 */
class DelegateAgentTool(
    private val specs: List<DelegateSpec>,
    private val maxCalls: Int,
    private val parentLimits: AgentLimits,
    private val clientFor: suspend (difficulty: String?) -> ChatModelClient,
    private val budget: RunBudget? = null,
    private val redactor: Redactor = Redactor(),
    private val temperature: Double? = null,
    private val reasoning: ReasoningConfig? = null,
    /** Several delegations of one turn may run at once. Only when nobody has to answer an approval card. */
    private val overlap: Boolean = false,
    private val log: (String) -> Unit = {},
) : AgentTool {
    init {
        require(specs.isNotEmpty()) { "delegation needs at least one specialist" }
        require(specs.map { it.id }.toSet().size == specs.size) { "duplicate specialist ids" }
        require(maxCalls >= 1) { "maxCalls must be at least 1" }
    }

    private val used = AtomicInteger(0)

    private val childLimits = parentLimits.copy(
        maxIterations = parentLimits.maxIterations.coerceAtMost(10),
        maxToolCalls = parentLimits.maxToolCalls.coerceAtMost(25),
        maxTotalTokens = parentLimits.maxTotalTokens.coerceAtMost(60_000),
        maxWallMs = parentLimits.maxWallMs.coerceAtMost(120_000),
    )

    override val name: String = TOOL_NAME

    override val description: String = buildString {
        append("Hands one focused task to a specialist sub-agent that works on its own and returns a short result. ")
        append("Use it when a specialist fits the task better than you do. Give it everything it needs in goal and context, it cannot see this conversation. ")
        append("Specialists: ")
        append(specs.joinToString("; ") { s -> "${s.id} (${s.name})" + s.useWhen.trim().takeIf { it.isNotEmpty() }?.let { ": ${it.take(160)}" }.orEmpty() })
    }

    /** Reading nothing and changing nothing itself: what the child does is judged call by call by the child's own policy. */
    override val risk: ToolRisk = ToolRisk.Read

    override val parallelSafe: Boolean = overlap

    override val timeoutMs: Long = childLimits.maxWallMs + 15_000

    override val parameters: Map<String, Any?> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "agentId" to mapOf("type" to "string", "enum" to specs.map { it.id }, "description" to "Which specialist."),
            "goal" to mapOf("type" to "string", "description" to "The task, stated so it can be done without asking you anything."),
            "context" to mapOf("type" to "string", "description" to "Facts, text or data the specialist needs."),
            "expectedOutput" to mapOf("type" to "string", "description" to "The shape of the answer you want back."),
            "difficulty" to mapOf("type" to "string", "enum" to DIFFICULTIES, "description" to "How hard the task is. May pick a cheaper or stronger model."),
        ),
        "required" to listOf("agentId", "goal"),
        "additionalProperties" to false,
    )

    override fun describeTarget(arguments: Map<String, Any?>): String = arguments["agentId"]?.toString().orEmpty().take(80)

    override suspend fun execute(arguments: Map<String, Any?>): ToolOutcome {
        val id = arguments["agentId"]?.toString().orEmpty().trim()
        val goal = arguments["goal"]?.toString().orEmpty().trim()
        if (goal.isEmpty()) return ToolOutcome("goal is required.", isError = true)
        val spec = specs.firstOrNull { it.id == id }
            ?: return ToolOutcome("There is no specialist \"${id.take(64)}\". Available: ${specs.joinToString { it.id }}.", isError = true)
        if (used.incrementAndGet() > maxCalls) {
            return ToolOutcome("This run already delegated $maxCalls tasks, which is the limit. Finish the rest yourself.", isError = true)
        }
        val difficulty = arguments["difficulty"]?.toString()?.trim()?.lowercase()?.takeIf { it in DIFFICULTIES }
        val context = arguments["context"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val expected = arguments["expectedOutput"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }

        val loop = AgentLoop(
            model = clientFor(difficulty),
            tools = ToolRegistry(spec.tools),
            policy = spec.policy(),
            limits = childLimits,
            memory = null,
            redactor = redactor,
            temperature = temperature,
            reasoning = reasoning,
            budget = budget,
            toolConcurrency = 1,
        )
        val instructions = buildString {
            append(spec.instructions.trim())
            append("\n\nYou were handed one task by another agent. Do only that task with the tools you have, then reply with a short, self-contained result.")
            if (expected != null) append("\nAnswer shape: ").append(expected)
        }
        val result = loop.run(instructions, goal, context, "delegate-${spec.id}")
        result.trace.forEach { log("sub-agent ${spec.id} tool ${it.tool}: ${it.status} ${it.detail}") }
        return when {
            result.outcome == AgentOutcome.Completed && result.text.isNotBlank() -> ToolOutcome(result.text)
            result.outcome == AgentOutcome.Completed -> ToolOutcome("${spec.name} finished without an answer.", isError = true)
            result.text.isNotBlank() -> ToolOutcome("${spec.name} stopped early (${result.error?.message ?: result.outcome.name}). Partial result: ${result.text}", isError = true)
            else -> ToolOutcome("${spec.name} could not finish: ${result.error?.message ?: result.outcome.name}", isError = true)
        }
    }

    companion object {
        const val TOOL_NAME = "delegate_to_agent"
        val DIFFICULTIES = listOf("low", "medium", "high")
    }
}
