package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.AgentLimits
import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.ChatMessage
import com.kaivoflow.core.ai.ChatRequest
import com.kaivoflow.core.ai.ChatResponse
import com.kaivoflow.core.ai.FakeTool
import com.kaivoflow.core.ai.Redactor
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubAgentDelegationTest {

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
        testSpec(id = "code.javascript", title = "JavaScript Code", category = StepCategory.Logic, params = listOf(ParamSpec("code", "Code snippet", ParamType.Text))),
        testSpec(id = "flow.if", title = "If Condition", category = StepCategory.Logic, params = listOf(ParamSpec("condition", "Condition", ParamType.Text))),
    )

    private val catalog = AssistantCatalog(NodeRegistry(specs.map { FakeExecutor(it) }))

    private fun newDraft(flow: Flow = Flow(id = "f1", name = "Flow 1")): FlowDraft {
        var counter = 0
        return FlowDraft(null, flow, newId = { "id_${++counter}" }, clock = { 0L })
    }

    @Test
    fun registryContainsAllDefaultSpecialists() {
        val registry = SubAgentRegistry.defaultRegistry()
        val all = registry.all()

        assertEquals(4, all.size)
        assertNotNull(registry.find("architecture_designer"))
        assertNotNull(registry.find("code_generator"))
        assertNotNull(registry.find("flow_debugger"))
        assertNotNull(registry.find("inline"))

        val summary = registry.summary()
        assertTrue(summary.contains("architecture_designer"))
        assertTrue(summary.contains("code_generator"))
        assertTrue(summary.contains("flow_debugger"))
    }

    @Test
    fun filterChildToolsBlocksDelegateSubagent() {
        val runner = SubAgentRunner(
            model = ScriptedModel(say("ok")),
            catalog = catalog,
        )
        val registry = SubAgentRegistry.defaultRegistry()
        val inlineSpec = registry.find("inline")!!

        val tools = listOf(
            FakeTool("search_nodes"),
            FakeTool("add_step"),
            FakeTool("delegate_subagent"),
        )

        val childTools = runner.filterChildTools(inlineSpec, tools)
        val toolNames = childTools.map { it.name }

        assertTrue(toolNames.contains("search_nodes"))
        assertTrue(toolNames.contains("add_step"))
        // Subagent must NEVER receive delegate_subagent (recursion prevention!)
        assertFalse(toolNames.contains("delegate_subagent"))
    }

    @Test
    fun everySpecialistGetsTheCoordinatorsFullToolsetExceptDelegationAndQuestions() {
        val runner = SubAgentRunner(model = ScriptedModel(say("ok")), catalog = catalog)
        val registry = SubAgentRegistry.defaultRegistry()
        val tools = listOf(
            FakeTool("get_node_schema"), FakeTool("update_step_params"), FakeTool("add_step"), FakeTool("remove_step"),
            FakeTool("check_flow"), FakeTool("test_step"), FakeTool("load_skill"),
            FakeTool("delegate_subagent"), // blocked: no delegating in circles
            FakeTool("submit_questions"), // blocked: only the coordinator talks to the person
        )
        registry.all().forEach { spec ->
            val names = runner.filterChildTools(spec, tools).map { it.name }
            assertTrue("${spec.id} must have the same tools as the coordinator", names.containsAll(listOf("get_node_schema", "update_step_params", "add_step", "remove_step", "check_flow", "test_step", "load_skill")))
            assertFalse(names.contains("delegate_subagent"))
            assertFalse(names.contains("submit_questions"))
        }
    }

    @Test
    fun delegateSubAgentToolValidatesMissingGoal() = runBlocking {
        val registry = SubAgentRegistry.defaultRegistry()
        val runner = SubAgentRunner(ScriptedModel(say("ok")), catalog)
        val draft = newDraft()

        val tool = DelegateSubAgentTool(
            registry = registry,
            runner = runner,
            draft = draft,
            toolsProvider = { emptyList() },
        )

        val result = tool.execute(mapOf("subAgentId" to "inline", "taskName" to "task1", "goal" to ""))
        assertTrue(result.isError)
        assertTrue(result.text.contains("'goal' is required"))
    }

    @Test
    fun delegateSubAgentExecutesChildAndAppliesEdits() = runBlocking {
        val registry = SubAgentRegistry.defaultRegistry()
        val draft = newDraft()
        val flowTools = FlowEditTools(draft, catalog)

        // Scripted model for the child agent:
        // 1. calls add_step
        // 2. answers with synthesis
        val childModel = ScriptedModel(
            call("add_step", mapOf("type" to "spark.manual", "name" to "Tap Start")),
            say("I added the Tap Start trigger step to the workflow."),
        )

        val runner = SubAgentRunner(
            model = childModel,
            catalog = catalog,
            parentLimits = AgentLimits(maxIterations = 5, maxToolCalls = 5),
        )

        val delegateTool = DelegateSubAgentTool(
            registry = registry,
            runner = runner,
            draft = draft,
            toolsProvider = { flowTools.all },
        )

        val outcome = delegateTool.execute(
            mapOf(
                "subAgentId" to "architecture_designer",
                "taskName" to "add_trigger",
                "goal" to "Add manual trigger to workflow",
            )
        )

        assertFalse(outcome.isError)
        assertTrue(outcome.text.contains("Status: completed"))
        assertTrue(outcome.text.contains("Draft Edits Applied: 1"))
        assertTrue(outcome.text.contains("Tap Start"))
        assertEquals(1, draft.flow.steps.size)
        assertEquals("spark.manual", draft.flow.steps[0].type)
    }

    @Test
    fun subAgentFailureDoesNotCrashParentTurn() = runBlocking {
        val registry = SubAgentRegistry.defaultRegistry()
        val draft = newDraft()

        // Scripted model that exhausts responses, simulating failure
        val failingModel = ScriptedModel(mutableListOf())

        val runner = SubAgentRunner(
            model = failingModel,
            catalog = catalog,
        )

        val delegateTool = DelegateSubAgentTool(
            registry = registry,
            runner = runner,
            draft = draft,
            toolsProvider = { emptyList() },
        )

        val outcome = delegateTool.execute(
            mapOf(
                "subAgentId" to "inline",
                "taskName" to "fail_task",
                "goal" to "Do something impossible",
            )
        )

        // Must report failed status cleanly, NOT throw an unhandled exception
        assertTrue(outcome.isError)
        assertTrue(outcome.text.contains("Status: failed"))
        assertTrue(outcome.text.contains("Error:"))
    }

    @Test
    fun assistantTurnWithDelegationCoordinator() = runBlocking {
        val startFlow = Flow("f1", "Test Flow", createdAt = 0L, updatedAt = 0L)

        // Coordinator model interactions:
        // 1. Coordinator delegates architecture design to subagent
        // 2. Subagent executes add_step and completes
        // 3. Coordinator receives outcome and answers the user
        val script = mutableListOf<(ChatRequest) -> ChatResponse>(
            // Turn 1 (Coordinator): Call delegate_subagent
            { _ ->
                call(
                    "delegate_subagent",
                    mapOf(
                        "subAgentId" to "architecture_designer",
                        "taskName" to "design_notification_flow",
                        "goal" to "Add notification step",
                    ),
                    text = "I will delegate the notification setup to the Architecture Designer specialist.",
                )
            },
            // Turn 2 (Subagent): Subagent calls add_step
            { _ ->
                call(
                    "add_step",
                    mapOf("type" to "device.notify", "name" to "Alert User"),
                )
            },
            // Turn 3 (Subagent): Subagent answers
            { _ ->
                say("Added 'Alert User' notification step.")
            },
            // Turn 4 (Coordinator): Coordinator synthesizes final answer
            { _ ->
                say("I have updated the workflow with a notification step as requested.")
            },
            // The draft has no Trigger, so the shape check sends the coordinator back twice before the turn ends.
            { _ -> say("I have updated the workflow with a notification step as requested.") },
            { _ -> say("I have updated the workflow with a notification step as requested.") },
        )

        val model = ScriptedModel(script)
        val assistantTurn = AssistantTurn(
            model = model,
            catalog = catalog,
        )

        val result = assistantTurn.run(
            prompt = "Please add a notification step to my flow",
            base = startFlow,
            history = emptyList(),
        )

        assertFalse(result.proposal?.flow == null)
        val flow = result.proposal?.flow!!
        assertEquals(1, flow.steps.size)
        assertEquals("device.notify", flow.steps[0].type)
        assertTrue(result.text.contains("notification step"))
        // an unfinished draft is never presented as done
        assertTrue(result.text.contains("not finished") && result.text.contains("no Trigger"))
        assertTrue(result.edits.isNotEmpty())
    }
}
