package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.AgentEvent
import com.kaivoflow.core.ai.AgentLimits
import com.kaivoflow.core.ai.ChatRequest
import com.kaivoflow.core.ai.ChatResponse
import com.kaivoflow.core.ai.NoticeKind
import com.kaivoflow.core.ai.ScriptedModel
import com.kaivoflow.core.ai.call
import com.kaivoflow.core.ai.say
import com.kaivoflow.core.engine.NodeRegistry
import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.Lifecycle
import com.kaivoflow.core.model.NodeKind
import com.kaivoflow.core.model.NodeRole
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoContinuationTest {

    private fun testSpec(
        id: String,
        title: String,
        category: StepCategory,
        kind: NodeKind = NodeKind.Action,
        params: List<ParamSpec> = emptyList(),
    ) = NodeSpec(
        id = id,
        title = title,
        category = category,
        categoryPath = "",
        subtitle = "subtitle for $id",
        iconKey = "icon",
        kind = kind,
        role = NodeRole.Main,
        lifecycle = Lifecycle.Stable,
        keywords = persistentListOf(),
        params = params.toImmutableList(),
        outputs = 1,
        outputLabels = persistentListOf(),
    )

    private class FakeExecutor(override val spec: NodeSpec) : StepExecutor {
        override suspend fun execute(context: StepContext): StepResult = StepResult(mapOf(0 to context.input))
    }

    private val specs = listOf(
        testSpec(id = "spark.manual", title = "Manual Start", category = StepCategory.Trigger, kind = NodeKind.Trigger),
        testSpec(id = "device.notify", title = "Show Notification", category = StepCategory.Device, params = listOf(ParamSpec("message", "Notification message", ParamType.Text))),
    )

    private val catalog = AssistantCatalog(NodeRegistry(specs.map { FakeExecutor(it) }))

    @Test
    fun autoContinuationRecoversFromIterationCapAndCompletesDraft() = runBlocking {
        val script = mutableListOf<(ChatRequest) -> ChatResponse>(
            // Batch 1 (Cap is 2 iterations):
            // Iteration 1: add trigger step
            { _ ->
                call("add_step", mapOf("type" to "spark.manual", "name" to "Manual Trigger"))
            },
            // Iteration 2: add notify step (hits maxIterations = 2)
            { _ ->
                call("add_step", mapOf("type" to "device.notify", "name" to "Notification Action"))
            },
            // Batch 2 (Auto-Continuation batch triggered!):
            // Iteration 1: connect steps
            { req ->
                val lastUserMsg = req.messages.last().text
                assertTrue(lastUserMsg.contains("Auto-Continuation"))
                call("connect_steps", mapOf("from" to "Manual Trigger", "to" to "Notification Action"))
            },
            // Iteration 2: Finalize answer
            { _ ->
                say("I have built the complete workflow with trigger and notification.\n```mermaid\nflowchart TD\nstep_1[\"Manual Trigger\"] --> step_2[\"Notification Action\"]\n```")
            },
        )

        var stepIdCounter = 0
        val assistantTurn = AssistantTurn(
            model = ScriptedModel(script),
            catalog = catalog,
            limits = AgentLimits(maxIterations = 2, maxToolCalls = 10),
            newId = { "step_${++stepIdCounter}" },
        )

        val notices = mutableListOf<AgentEvent.Notice>()
        val result = assistantTurn.run(
            prompt = "Build a multi-step workflow with manual trigger and notify",
            base = null,
            history = emptyList(),
            onEvent = { ev ->
                if (ev is AgentEvent.Notice) notices.add(ev)
            }
        )

        // Verify continuation notice was emitted
        assertTrue(notices.any { it.kind == NoticeKind.Continue && it.message.contains("Auto-continuing") })

        // Verify successful completion despite maxIterations=2
        assertNull(result.failure)
        assertNotNull(result.proposal?.flow)
        val flow = result.proposal?.flow!!
        assertEquals(2, flow.steps.size)
        assertEquals(1, flow.streams.size)
        assertTrue(result.edits.size >= 3)
    }

    @Test
    fun stagedPlanningInstructionsIncludedInSystemPrompt() {
        val instructions = AssistantPrompt.instructions(catalog)
        assertTrue(instructions.contains("Staged Planning & Blueprint First"))
        assertTrue(instructions.contains("Response Style & Communication Guardrails"))
        assertTrue(instructions.contains("Execute in Structured Batches"))
        assertTrue(instructions.contains("Be extremely concise in your visible responses"))
        assertTrue(instructions.contains("get_step_context"))
        assertTrue(instructions.contains("Sub-Workflows & Modular Composition"))
        assertTrue(instructions.contains("flow.subflow"))
    }

    @Test
    fun getStepContextReturnsUpstreamDownstreamAndParameters() = runBlocking {
        var idCounter = 0
        val draft = FlowDraft(null, Flow("f1", "Test Flow", createdAt = 1000L, updatedAt = 1000L), { "id_${++idCounter}" }, { 1000L })
        draft.add(catalog, "spark.manual", "Manual Trigger", emptyMap(), null)
        draft.add(catalog, "device.notify", "Notification", mapOf("message" to "Hello"), "Manual Trigger")

        val tools = FlowEditTools(draft, catalog).all
        val stepContextTool = tools.first { it.name == "get_step_context" }

        val outcome = stepContextTool.execute(mapOf("step" to "Notification"))
        assertNotNull(outcome.text)
        val text = outcome.text
        assertTrue(text.contains("<step_context name=\"Notification\""))
        assertTrue(text.contains("Manual Trigger"))
        assertTrue(text.contains("Hello"))
    }

    @Test
    fun autoFixConnectionsConnectsUnambiguousSequentialSteps() {
        var idCounter = 0
        val draft = FlowDraft(null, Flow("f1", "Test Flow", createdAt = 1000L, updatedAt = 1000L), { "id_${++idCounter}" }, { 1000L })
        // Add trigger and action without connecting them
        draft.add(catalog, "spark.manual", "Manual Trigger", emptyMap(), null)
        draft.add(catalog, "device.notify", "Notification Action", emptyMap(), null)

        assertEquals(0, draft.flow.streams.size)

        // Run autoFixConnections
        val fixed = draft.autoFixConnections(catalog)
        assertEquals(1, fixed.size)
        assertEquals(1, draft.flow.streams.size)
        assertEquals("Notification Action", draft.flow.step(draft.flow.streams.first().toStepId)?.name)
    }

    @Test
    fun agentLoopCompactsOlderToolResponsesBeyondRecentFour() = runBlocking {
        val script = (1..5).map { call("test_tool", mapOf("step" to it), id = "c$it") } + say("All done!")
        val model = ScriptedModel(script.map { r -> { _: ChatRequest -> r } }.toMutableList())
        val tool = object : com.kaivoflow.core.ai.AgentTool {
            override val name = "test_tool"
            override val description = "test"
            override val parameters = mapOf("type" to "object", "properties" to mapOf("step" to mapOf("type" to "integer")))
            override val risk = com.kaivoflow.core.ai.ToolRisk.Read
            override suspend fun execute(arguments: Map<String, Any?>) =
                com.kaivoflow.core.ai.ToolOutcome("Detailed output for step ${arguments["step"]} with long text and lots of tokens")
        }
        val loop = com.kaivoflow.core.ai.AgentLoop(
            model = model,
            tools = com.kaivoflow.core.ai.ToolRegistry(listOf(tool)),
            policy = com.kaivoflow.core.ai.ApprovalPolicy(com.kaivoflow.core.ai.ApprovalHost.Interactive, null),
            limits = AgentLimits(maxIterations = 10),
        )
        val res = loop.run(null, "Run 5 steps", null)
        assertTrue(res.isSuccess)
        assertEquals("All done!", res.text)

        val lastRequest = model.requests.last()
        val toolMessages = lastRequest.messages.filter { it.role == com.kaivoflow.core.ai.Role.Tool }
        assertEquals(5, toolMessages.size)
        // Earliest tool call (index 0) must be summarized
        assertTrue(toolMessages[0].text.startsWith("[Previous tool result:"))
        // Most recent 4 tool calls (indices 1..4) should preserve their full output
        assertTrue(toolMessages[4].text.contains("Detailed output for step 5"))
    }
}
