package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.AgentLimits
import com.kaivoflow.core.ai.AgentLoop
import com.kaivoflow.core.ai.AgentOutcome
import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.ApprovalCallback
import com.kaivoflow.core.ai.ApprovalDecision
import com.kaivoflow.core.ai.ApprovalHost
import com.kaivoflow.core.ai.ApprovalPolicy
import com.kaivoflow.core.ai.ChatMessage
import com.kaivoflow.core.ai.FakeTool
import com.kaivoflow.core.ai.Role
import com.kaivoflow.core.ai.ScriptedModel
import com.kaivoflow.core.ai.ToolOutcome
import com.kaivoflow.core.ai.ToolRegistry
import com.kaivoflow.core.ai.ToolRisk
import com.kaivoflow.core.ai.ToolStatus
import com.kaivoflow.core.ai.call
import com.kaivoflow.core.ai.knowledge.KnowledgeDoc
import com.kaivoflow.core.ai.knowledge.KnowledgeIndex
import com.kaivoflow.core.ai.knowledge.KnowledgeLimits
import com.kaivoflow.core.ai.knowledge.SearchKnowledgeTool
import com.kaivoflow.core.ai.say
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.model.StreamEdge
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Resume with full tool context, budget-based compaction, per-call risk, the sandbox test bench and knowledge search. */
class AgentEngineeringTest {

    // ------------------------------------------------------------------------------------------------ resume

    @Test fun `a resumed run still has every earlier tool call and result, and stays a valid conversation`() = runBlocking {
        val model = ScriptedModel(
            call("lookup", mapOf("q" to "schema"), id = "1"),
            call("lookup", mapOf("q" to "more"), id = "2"),
            say("done"),
        )
        val loop = AgentLoop(model, ToolRegistry(listOf(FakeTool("lookup"))), ApprovalPolicy(ApprovalHost.Unattended), AgentLimits(maxIterations = 2))
        val first = loop.run(null, "build it")
        assertEquals(AgentOutcome.IterationLimit, first.outcome)
        val second = loop.run(null, "continue", resume = first.transcript)
        assertTrue(second.isSuccess)
        val seen = model.requests.last().messages
        // the first round's results are still there, word for word
        assertTrue(seen.any { it.role == Role.Tool && it.text.contains("result for schema") })
        assertTrue(seen.any { it.role == Role.Tool && it.text.contains("result for more") })
        // a run that stopped on tool results gets an assistant turn before the next user message
        val i = seen.indexOfLast { it.role == Role.User && it.text.startsWith("continue") }
        assertEquals(Role.Assistant, seen[i - 1].role)
    }

    // ------------------------------------------------------------------------------------------------ compaction

    @Test fun `nothing is shortened while the history fits, and a loaded skill outlives older data`() = runBlocking {
        val skill = FakeTool("load_skill") { ToolOutcome("Loaded skill 'X': " + "s".repeat(3_000)) }
        val big = FakeTool("big") { ToolOutcome("b".repeat(3_000)) }
        val script = listOf(call("load_skill", mapOf("q" to "x"), id = "s")) + (1..8).map { call("big", mapOf("q" to "$it"), id = "b$it") } + say("ok")
        val model = ScriptedModel(*script.toTypedArray())
        val r = AgentLoop(model, ToolRegistry(listOf(skill, big)), ApprovalPolicy(ApprovalHost.Unattended), AgentLimits(maxIterations = 20, maxContextChars = 26_000)).run(null, "go")
        assertTrue(r.isSuccess)
        val early = model.requests[3].messages.filter { it.role == Role.Tool }
        assertTrue("small history is untouched", early.all { it.text.length >= 3_000 })
        val last = model.requests.last().messages.filter { it.role == Role.Tool }
        assertTrue("the skill is kept whole", last.first().text.contains("Loaded skill 'X': " + "s".repeat(3_000)))
        assertTrue("old data results were shortened", last.any { it.text.startsWith("[shortened earlier result of big") })
        assertTrue("the newest result is whole", last.last().text.contains("b".repeat(3_000)))
    }

    // ------------------------------------------------------------------------------------------------ per-call risk

    private class Tester : AgentTool {
        override val name = "test_it"
        override val description = "test"
        override val parameters: Map<String, Any?> = mapOf("type" to "object", "properties" to mapOf("realRun" to mapOf("type" to "boolean")))
        override val risk = ToolRisk.Read
        var runs = 0
        override fun riskFor(arguments: Map<String, Any?>) = if (arguments["realRun"] == true) ToolRisk.ExternalEffect else ToolRisk.Read
        override suspend fun execute(arguments: Map<String, Any?>): ToolOutcome { runs++; return ToolOutcome("ran") }
    }

    @Test fun `a simulated test runs freely but a real run asks the person first`() = runBlocking {
        val asked = mutableListOf<ToolRisk>()
        val policy = ApprovalPolicy(ApprovalHost.Interactive, ApprovalCallback { asked += it.risk; ApprovalDecision.Denied("no") })
        val t = Tester()
        val model = ScriptedModel(call("test_it", emptyMap(), id = "1"), call("test_it", mapOf("realRun" to true), id = "2"), say("ok"))
        val r = AgentLoop(model, ToolRegistry(listOf(t)), policy, AgentLimits()).run(null, "go")
        assertEquals(1, t.runs)
        assertEquals(listOf(ToolRisk.ExternalEffect), asked)
        assertEquals(listOf(ToolStatus.Ok, ToolStatus.Denied), r.trace.map { it.status })
        // nobody there: the real run is refused, the simulated one still works
        val t2 = Tester()
        val m2 = ScriptedModel(call("test_it", mapOf("realRun" to true), id = "1"), call("test_it", emptyMap(), id = "2"), say("ok"))
        AgentLoop(m2, ToolRegistry(listOf(t2)), ApprovalPolicy(ApprovalHost.Unattended), AgentLimits()).run(null, "go")
        assertEquals(1, t2.runs)
    }

    // ------------------------------------------------------------------------------------------------ test bench

    private fun step(id: String, type: String, name: String = id, params: Map<String, Any?> = emptyMap()) =
        StepNode(id = id, type = type, name = name, params = persistentMapOf<String, Any?>().putAll(params))

    /** battery trigger -> set (adds msg) -> if (level < 20) -> notify (true) / noop (false) */
    private fun flow(level: Int = 12) = Flow(
        id = "f", name = "f",
        steps = persistentListOf(
            step("t", "spark.battery", "Battery Low", mapOf("threshold" to level)),
            step("s", "data.set", "Make text"),
            step("i", "flow.if", "Is low"),
            step("n", "device.notify", "Alert", mapOf("title" to "Low", "body" to "{{ \$json.msg }}")),
            step("o", "flow.noop", "Fine"),
        ),
        streams = persistentListOf(
            StreamEdge("e1", "t", "s"), StreamEdge("e2", "s", "i"),
            StreamEdge("e3", "i", "n", fromPort = 0), StreamEdge("e4", "i", "o", fromPort = 1),
        ),
    )

    /** A fake engine: set adds msg, if splits on level < 20, everything else passes items through. */
    private class FakeEngine : StepTester {
        val ran = mutableListOf<String>()
        val inputs = mutableMapOf<String, List<FlowData>>()
        override suspend fun test(flow: Flow, stepId: String, input: List<FlowData>, upstream: Map<String, Map<Int, List<FlowData>>>): StepTestResult {
            ran += stepId
            inputs[stepId] = input
            val step = flow.step(stepId)!!
            val ports = when (step.type) {
                "data.set" -> mapOf(0 to input.map { it.copy(json = it.json + ("msg" to "level is ${it.json["level"]}")) })
                "flow.if" -> input.partition { ((it.json["level"] as? Number)?.toInt() ?: 100) < 20 }.let { (y, n) -> mapOf(0 to y, 1 to n) }
                else -> mapOf(0 to input)
            }
            return StepTestResult(true, null, ports)
        }
    }

    private fun bench(f: Flow, engine: StepTester) = DraftTestBench(FlowDraft(null, f, { "x" }, { 0L }), engine, clock = { 1L })

    @Test fun `testing a deep Step feeds it what its parents really produce, down the right branch`() = runBlocking {
        val engine = FakeEngine()
        val r = bench(flow(level = 12), engine).testStep("Alert", null, realRun = false)
        assertTrue(r.ok)
        // the trigger gave its sample, set and if really ran, in order
        assertEquals(listOf("s", "i"), engine.ran)
        // the notification was not sent: it is simulated, and the report says what it would do
        assertTrue(r.text.contains("simulated") && r.text.contains("body="))
        assertTrue("the real input shows the field the set Step added", r.text.contains("level is 12"))
    }

    @Test fun `the whole draft test follows branches and reports the one not taken`() = runBlocking {
        val r = bench(flow(level = 50), FakeEngine()).testFlow(null, realRun = false)
        assertTrue(r.text, r.text.contains("\"Alert\" (n, device.notify): OK; no items"))
        assertTrue(r.text.contains("\"Fine\" (o, flow.noop): OK; port 0: 1"))
    }

    @Test fun `results are reused until something they depend on changes`() = runBlocking {
        val engine = FakeEngine()
        val f = flow()
        val draft = FlowDraft(null, f, { "x" }, { 0L })
        val b = DraftTestBench(draft, engine, clock = { 1L })
        b.testStep("Is low", null, false)
        b.testStep("Is low", null, false)
        assertEquals(listOf("s", "i"), engine.ran)
        // change the set Step: it and everything after it is computed again
        draft.loadBase(f.copy(steps = persistentListOf<StepNode>().addAll(f.steps.map { if (it.id == "s") it.copy(params = persistentMapOf("x" to 1)) else it })))
        b.testStep("Is low", null, false)
        // only the changed Step runs again: the if Step gets the same items as before, so its result still holds
        assertEquals(listOf("s", "i", "s"), engine.ran)
    }

    @Test fun `a real run is as risky as its riskiest Step, a sandbox run is a read`() {
        val b = bench(flow(), FakeEngine())
        assertEquals(ToolRisk.Read, b.riskFor(null, realRun = false))
        assertEquals(ToolRisk.ExternalEffect, b.riskFor(null, realRun = true))
        assertEquals("a branch Step is safe to run for real", ToolRisk.Read, b.riskFor("Is low", realRun = true))
    }

    @Test fun `the data mapping lists the real fields and expressions that work`() = runBlocking {
        val r = bench(flow(), FakeEngine()).dataFor("Is low")
        assertTrue(r.text, r.text.contains("{{ \$json.msg }}"))
        assertTrue(r.text.contains("{{ \$step(\"Make text\").first.level }}"))
        assertFalse(r.text.contains(").json."))
    }

    // ------------------------------------------------------------------------------------------------ pinned outputs

    /** battery trigger -> location -> if (at home) -> notify (true) / noop (false): the Flow from the live phone run. */
    private fun homeFlow() = Flow(
        id = "h", name = "h",
        steps = persistentListOf(
            step("t", "spark.battery", "Battery Low", mapOf("threshold" to 15)),
            step("l", "device.location", "Get Location"),
            step("i", "flow.if", "At Home"),
            step("n", "device.notify", "Alert", mapOf("title" to "Low", "body" to "Charge it")),
            step("o", "flow.noop", "Away"),
        ),
        streams = persistentListOf(
            StreamEdge("e1", "t", "l"), StreamEdge("e2", "l", "i"),
            StreamEdge("e3", "i", "n", fromPort = 0), StreamEdge("e4", "i", "o", fromPort = 1),
        ),
    )

    /** A fake engine whose if Step is true when the location is within the small box around home. */
    private val homeEngine = StepTester { flow, stepId, input, _ ->
        val step = flow.step(stepId)!!
        val ports = if (step.type == "flow.if") input.partition { item ->
            val lat = ((item.json["location"] as? Map<*, *>)?.get("latitude") as? Number)?.toDouble() ?: 0.0
            lat in 20.2950..20.2972
        }.let { (y, n) -> mapOf(0 to y, 1 to n) } else mapOf(0 to input)
        StepTestResult(true, null, ports)
    }

    @Test fun `a simulated location still gives the next Step the fields it reads`() = runBlocking {
        val r = bench(homeFlow(), homeEngine).testStep("At Home", null, realRun = false)
        // the private read is not done for real, but its sample has the real shape, so the if Step can evaluate it
        assertTrue(r.text, r.text.contains("\"location\"") && r.text.contains("latitude"))
        assertTrue(bench(homeFlow(), homeEngine).testStep("Get Location", null, false).text.contains("realistic sample"))
    }

    @Test fun `pinning an earlier Step's output tests each branch of the if`() = runBlocking {
        val b = bench(homeFlow(), homeEngine)
        val home = b.testFlow(null, false, mapOf("Get Location" to mapOf("location" to mapOf("latitude" to 20.2961, "longitude" to 85.8245))))
        assertTrue(home.text, home.text.contains("\"Alert\" (n, device.notify): OK (simulated); port 0: 1"))
        assertTrue(home.text.contains("\"Away\" (o, flow.noop): OK; no items"))
        assertTrue(home.text.contains("Pinned test output"))
        // pins are matched by id too, and the other case takes the other branch
        val away = b.testFlow(null, false, mapOf("l" to mapOf("location" to mapOf("latitude" to 28.6, "longitude" to 77.2))))
        assertTrue(away.text, away.text.contains("\"Away\" (o, flow.noop): OK; port 0: 1"))
        assertTrue(away.text.contains("\"Alert\" (n, device.notify): OK; no items"))
        // a pin lasts for one call only
        val plain = b.testFlow(null, false)
        assertFalse(plain.text.contains("Pinned test output"))
    }

    // ------------------------------------------------------------------------------------------------ knowledge

    @Test fun `knowledge search finds the passage that answers, not the whole manual`() = runBlocking {
        val filler = (1..80).joinToString("\n\n") { "Section $it talks about unrelated topics like weather, music and travel plans for the summer." }
        val docs = listOf(
            KnowledgeDoc("Manual", filler + "\n\nRefund policy: customers get a full refund within 14 days if the box is unopened."),
            KnowledgeDoc("Prices", "The premium plan costs 499 rupees per month. The basic plan is free."),
        )
        assertFalse(KnowledgeLimits.fitsInline(docs))
        val index = KnowledgeIndex(docs)
        val hit = index.search("refund days").first()
        assertTrue(hit.passage.text.contains("14 days"))
        val out = SearchKnowledgeTool(index, docs.map { it.title }).execute(mapOf("query" to "premium plan price"))
        assertTrue(out.text.contains("499 rupees") && out.text.contains("[Prices"))
        assertTrue(out.text.length < 2_500)
        val none = SearchKnowledgeTool(index, docs.map { it.title }).execute(mapOf("query" to "zzqx"))
        assertTrue(none.text.contains("No passage matches"))
    }

    // ------------------------------------------------------------------------------------------------ continuation

    @Test fun `continuation goes on while each round makes progress and stops on a round that does nothing`() {
        val p = ContinuationPolicy
        val base = ContinuationPolicy.Snapshot(0, 5)
        val limitHit = com.kaivoflow.core.ai.AgentResult(AgentOutcome.IterationLimit, "", null, com.kaivoflow.core.ai.Usage(0, 0), 1, 0, emptyList(), null, null)
        assertTrue(p.shouldContinue(limitHit, base, ContinuationPolicy.Snapshot(3, 5), 0))
        assertTrue("fewer problems is progress too", p.shouldContinue(limitHit, base, ContinuationPolicy.Snapshot(0, 2), 5))
        assertFalse("a round that changed nothing ends it", p.shouldContinue(limitHit, base, base, 0))
        assertFalse("never past the cap", p.shouldContinue(limitHit, base, ContinuationPolicy.Snapshot(9, 0), ContinuationPolicy.MAX_ROUNDS))
        assertFalse(p.shouldContinue(limitHit.copy(outcome = AgentOutcome.Completed), base, ContinuationPolicy.Snapshot(3, 5), 0))
    }

    @Test fun `a summary that carries the transcript forward is never lost on compaction`() {
        val note = com.kaivoflow.core.ai.ConversationCompactor.compact((1..12).flatMap { listOf(ChatMessage.user("ask $it"), ChatMessage.assistant("did $it")) }, keepRecent = 4)
        assertTrue(note.first().text.startsWith(com.kaivoflow.core.ai.ConversationCompactor.HEADER))
        assertNull(note.firstOrNull { it.role == Role.Tool })
    }
}
