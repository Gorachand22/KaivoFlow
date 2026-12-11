package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.AgentLimits
import com.kaivoflow.core.ai.AgentLoop
import com.kaivoflow.core.ai.AgentOutcome
import com.kaivoflow.core.ai.ApprovalHost
import com.kaivoflow.core.ai.ApprovalPolicy
import com.kaivoflow.core.ai.FakeTool
import com.kaivoflow.core.ai.Role
import com.kaivoflow.core.ai.ScriptedModel
import com.kaivoflow.core.ai.ToolOutcome
import com.kaivoflow.core.ai.ToolRegistry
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
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The failures seen in a real Ask AI chat, replayed with scripted models: two identical "Low Battery Alert" Steps nobody
 * connected, a second Trigger tried again and again, a Step that could not be removed by name, a worker cut off at 12 steps,
 * and a draft handed over as finished while the check still listed problems.
 */
class AskAiRobustnessTest {
    private fun spec(id: String, title: String, kind: NodeKind = NodeKind.Action, params: List<ParamSpec> = emptyList()) = NodeSpec(
        id = id, title = title, category = if (kind == NodeKind.Trigger) StepCategory.Trigger else StepCategory.Device, categoryPath = "",
        subtitle = "subtitle for $id", iconKey = "icon", kind = kind, role = NodeRole.Main, lifecycle = Lifecycle.Stable,
        keywords = persistentListOf(), params = params.toImmutableList(), outputs = 1, outputLabels = persistentListOf(),
    )

    private class Exec(override val spec: NodeSpec) : StepExecutor {
        override suspend fun execute(context: StepContext): StepResult = StepResult(mapOf(0 to context.input))
    }

    private val catalog = AssistantCatalog(
        NodeRegistry(
            listOf(
                spec("spark.battery", "Battery low", NodeKind.Trigger),
                spec("spark.geofence", "Arrive somewhere", NodeKind.Trigger),
                spec("device.notify", "Show a notification", params = listOf(ParamSpec("text", "Message", ParamType.Text))),
                spec("device.location", "Current location"),
                spec("device.torch", "Torch"),
            ).map { Exec(it) },
        ),
    )

    private fun draft(): FlowDraft {
        var n = 0
        val f = Flow(id = "f", name = "Flow")
        return FlowDraft(null, f, newId = { "id${++n}" }, clock = { 0L })
    }

    private fun idOf(text: String) = Regex("id=(step_\\w+)").find(text)!!.groupValues[1]

    // ------------------------------------------------------------------ the draft refuses the mistakes

    @Test fun `adding the same Step twice is refused and points at the one that exists`() {
        val d = draft()
        val first = d.add(catalog, "device.notify", "Low Battery Alert", emptyMap(), null)
        val again = d.add(catalog, "device.notify", "Low Battery Alert", emptyMap(), null)
        assertEquals(1, d.flow.steps.size)
        assertTrue(again.contains("already has") && again.contains(idOf(first)))
        assertFalse(d.edits.last().ok)
    }

    @Test fun `two Steps of different types never share a name, so a name always finds one Step`() {
        val d = draft()
        d.add(catalog, "device.notify", "Alert", emptyMap(), null)
        val second = d.add(catalog, "device.torch", "Alert", emptyMap(), null)
        assertTrue(second.contains("\"Alert 2\""))
        assertEquals(setOf("Alert", "Alert 2"), d.flow.steps.map { it.name }.toSet())
        assertEquals("device.torch", d.find("alert 2")!!.type)
    }

    @Test fun `a second Trigger is refused with a way forward, not just a no`() {
        val d = draft()
        d.add(catalog, "spark.battery", "Battery Trigger", emptyMap(), null)
        val msg = d.add(catalog, "spark.geofence", "Home", emptyMap(), null)
        assertEquals(1, d.flow.steps.size)
        assertTrue(msg.contains("exactly one Trigger") && msg.contains("Battery Trigger"))
        assertTrue("it must suggest reading the other condition with a Step", msg.contains("flow.if"))
    }

    @Test fun `a name shared by two Steps is reported as ambiguous with their ids, not as missing`() {
        // Flows saved before the guard can still hold twins; removing one by name used to fail with "There is no Step".
        val twinsFlow = draft().also {
            it.add(catalog, "device.notify", "Alert", emptyMap(), null)
            it.add(catalog, "device.torch", "Alert", emptyMap(), null)
        }.flow
        val steps = twinsFlow.steps.map { it.copy(name = "Alert") }
        var n = 100
        val d = FlowDraft(null, twinsFlow.copy(steps = steps.toImmutableList()), newId = { "x${++n}" }, clock = { 0L })
        val msg = d.remove("Alert")
        assertTrue(msg.contains("matches 2 Steps") && msg.contains(steps[0].id) && msg.contains(steps[1].id))
        assertEquals("removing by id works", "Removed ${steps[0].id}", d.remove(steps[0].id))
    }

    // ------------------------------------------------------------------ the check sees what a person sees

    @Test fun `the exact flow from the real chat is reported as broken, step by step`() {
        // Two identical notifications, no Trigger, nothing connected.
        val d = draft()
        val a = idOf(d.add(catalog, "device.notify", "Low Battery Alert", emptyMap(), null))
        val base = d.flow
        val twin = base.steps.single().copy(id = "step_twin")
        val broken = base.copy(steps = (base.steps + twin).toImmutableList())
        val issues = FlowStructure.check(broken).map { it.message }
        assertTrue(issues.any { it.contains("no Trigger") })
        assertTrue(issues.any { it.contains("exists 2 times") && it.contains(a) && it.contains("step_twin") })
        val tools = FlowEditTools(FlowDraft(null, broken, { "q" }, { 0L }), catalog)
        val check = runBlocking { tools.all.first { it.name == "check_flow" }.execute(emptyMap()) }
        assertTrue(check.text.contains("problem(s)") && check.text.contains("exists 2 times"))
    }

    @Test fun `a Step that hangs off nothing is unreachable even if it has an input`() {
        val d = draft()
        val t = idOf(d.add(catalog, "spark.battery", "Start", emptyMap(), null))
        val ok = idOf(d.add(catalog, "device.notify", "Alert", emptyMap(), t))
        val island1 = idOf(d.add(catalog, "device.torch", "Island A", emptyMap(), null))
        val island2 = idOf(d.add(catalog, "device.location", "Island B", emptyMap(), island1))
        val issues = FlowStructure.check(d.flow)
        val ids = issues.flatMap { it.stepIds }.toSet()
        assertEquals(setOf(island1, island2), ids)
        assertFalse(ok in ids)
        assertTrue(FlowStructure.check(d.flow.copy(steps = d.flow.steps.filter { it.id != island1 && it.id != island2 }.toImmutableList(), streams = d.flow.streams.filter { it.fromStepId != island1 }.toImmutableList())).isEmpty())
    }

    // ------------------------------------------------------------------ the loop stops repeating a failing call

    @Test fun `the same failing call asked twice is answered with an order to change approach`() = runBlocking {
        val failing = FakeTool("add_trigger") { ToolOutcome("The Flow already has a Trigger.", isError = true) }
        val model = ScriptedModel(
            call("add_trigger", mapOf("q" to "x"), id = "1"),
            call("add_trigger", mapOf("q" to "x"), id = "2"),
            say("ok"),
        )
        val r = AgentLoop(model, ToolRegistry(listOf(failing)), ApprovalPolicy(ApprovalHost.Unattended), AgentLimits()).run(null, "go")
        assertEquals(AgentOutcome.Completed, r.outcome)
        val second = model.requests[2].messages.last { it.role == Role.Tool }.text
        assertTrue(second.contains("exact call") && second.contains("different approach"))
        val first = model.requests[1].messages.last { it.role == Role.Tool }.text
        assertFalse(first.contains("exact call"))
    }

    // ------------------------------------------------------------------ the worker is as capable as the coordinator

    @Test fun `a worker that runs out of steps carries on instead of failing at the limit`() = runBlocking {
        val d = draft()
        val tools = FlowEditTools(d, catalog).all
        val model = ScriptedModel(
            // worker run 1: only edits, never finishes within its 3 steps
            call("add_step", mapOf("type" to "spark.battery", "name" to "Start"), id = "a"),
            call("add_step", mapOf("type" to "device.notify", "name" to "Alert", "after" to "Start"), id = "b"),
            call("add_step", mapOf("type" to "device.torch", "name" to "Flash", "after" to "Alert"), id = "c"),
            // worker run 2 (continuation): finishes
            say("Built Start -> Alert -> Flash."),
        )
        val runner = SubAgentRunner(model, catalog, parentLimits = AgentLimits(maxIterations = 3, maxToolCalls = 10))
        val out = runner.runSubAgent(
            SubAgentRegistry.defaultRegistry().find("architecture_designer")!!, "build", "build the flow", null, null, d, tools,
        )
        assertEquals("completed", out.status)
        assertEquals(3, d.flow.steps.size)
        assertTrue("the coordinator gets the exact draft back", out.formatForParent().contains("Draft now (3 Steps"))
        assertTrue(out.formatForParent().contains("Shape check: no problems."))
        // the continuation told the worker where it stood
        val continuation = model.requests.last().messages.last { it.role == Role.User }.text
        assertTrue(continuation.contains("Continue the delegated task") && continuation.contains("Draft now"))
    }

    @Test fun `a worker sees every coordinator tool but cannot delegate or question the person`() {
        val d = draft()
        val all = FlowEditTools(d, catalog).all + FakeTool("delegate_subagent") + FakeTool("submit_questions") + FakeTool("test_step")
        val runner = SubAgentRunner(ScriptedModel(say("x")), catalog)
        val names = runner.filterChildTools(SubAgentRegistry.defaultRegistry().find("code_generator")!!, all).map { it.name }
        assertTrue(names.containsAll(listOf("add_step", "remove_step", "check_flow", "test_step", "get_step_context")))
        assertFalse("delegate_subagent" in names || "submit_questions" in names)
    }

    @Test fun `delegation is not cut off by the usual tool timeout and does not eat the coordinators clock`() {
        val d = draft()
        val tool = DelegateSubAgentTool(SubAgentRegistry.defaultRegistry(), SubAgentRunner(ScriptedModel(say("x")), catalog), d, { emptyList() })
        assertTrue(tool.timeoutMs!! > 120_000L)
        assertTrue(tool.pausesRunClock)
        assertTrue(tool.parallelSafe)
    }

    @Test fun `the coordinator never sees a failed worker as a crash and still gets the draft`() = runBlocking {
        val d = draft()
        d.add(catalog, "spark.battery", "Start", emptyMap(), null)
        val runner = SubAgentRunner(ScriptedModel(mutableListOf()), catalog)
        val out = runner.runSubAgent(SubAgentRegistry.defaultRegistry().find("inline")!!, "t", "g", null, null, d, FlowEditTools(d, catalog).all)
        assertEquals("failed", out.status)
        assertTrue(out.formatForParent().contains("Draft now (1 Steps"))
    }

    @Test fun `workers started in one turn all run and their edits all land in the shared draft`() = runBlocking {
        val d = draft()
        val tools = FlowEditTools(d, catalog).all
        // Two workers; each is scripted by the request it receives, so the order they run in does not matter.
        val model = object : com.kaivoflow.core.ai.ChatModelClient {
            override suspend fun complete(request: com.kaivoflow.core.ai.ChatRequest): com.kaivoflow.core.ai.ChatResponse {
                val goal = request.messages.first().text
                val calls = request.messages.count { it.role == Role.Tool }
                return when {
                    calls == 0 && goal.contains("worker A") -> call("add_step", mapOf("type" to "device.notify", "name" to "From A"), id = "a")
                    calls == 0 && goal.contains("worker B") -> call("add_step", mapOf("type" to "device.torch", "name" to "From B"), id = "b")
                    else -> say("done")
                }
            }
        }
        val runner = SubAgentRunner(model, catalog)
        val spec = SubAgentRegistry.defaultRegistry().find("inline")!!
        val a = async { runner.runSubAgent(spec, "a", "worker A", null, null, d, tools) }
        val b = async { runner.runSubAgent(spec, "b", "worker B", null, null, d, tools) }
        assertEquals("completed", a.await().status); assertEquals("completed", b.await().status)
        assertEquals(setOf("From A", "From B"), d.flow.steps.map { it.name }.toSet())
    }
}
