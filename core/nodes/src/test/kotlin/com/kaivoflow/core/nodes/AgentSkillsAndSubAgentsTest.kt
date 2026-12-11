package com.kaivoflow.core.nodes

import com.kaivoflow.core.ai.ChatModelClient
import com.kaivoflow.core.ai.ChatRequest
import com.kaivoflow.core.ai.ChatResponse
import com.kaivoflow.core.ai.FinishReason
import com.kaivoflow.core.ai.ModelConfig
import com.kaivoflow.core.ai.ReasoningEffort
import com.kaivoflow.core.ai.Role
import com.kaivoflow.core.ai.ToolCall
import com.kaivoflow.core.ai.Usage
import com.kaivoflow.core.engine.ExecutionMode
import com.kaivoflow.core.engine.HttpGateway
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.nodes.ai.agents.AgentNode
import com.kaivoflow.core.nodes.ai.agents.ToolStepResolver
import com.kaivoflow.core.nodes.ai.shared.ChatModelFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Agent step with skills, sub-agents, reasoning and tool concurrency, as the Agent Builder compiles them. Every model is a fake. */
class AgentSkillsAndSubAgentsTest {
    private class Script(vararg r: ChatResponse) : ChatModelClient {
        private val queue = r.toMutableList()
        val requests = mutableListOf<ChatRequest>()
        override suspend fun complete(request: ChatRequest): ChatResponse { requests += request; return queue.removeAt(0) }
    }

    private fun answer(text: String) = ChatResponse(text, usage = Usage(11, 4))
    private fun toolCall(name: String, args: Map<String, Any?>, id: String = "c1") = ChatResponse("", listOf(ToolCall(id, name, args)), Usage(20, 5), FinishReason.ToolCalls)

    private val chatModel = mapOf("provider" to "openai", "model" to "gpt-test", "credential" to "cred-1")

    private fun node(model: ChatModelClient, factory: ChatModelFactory = ChatModelFactory { _: HttpGateway, _: ModelConfig -> model }) =
        AgentNode(ToolStepResolver { t -> NodeCatalog.executors().firstOrNull { it.spec.id == t } }, factory)

    private fun AgentNode.run(params: Map<String, Any?>, mode: ExecutionMode = ExecutionMode.Production): StepResult {
        val c = ctx(stepOf(spec.id, params = params), listOf(item("text" to "hello"))).copy(spec = spec, mode = mode)
        return runBlocking { execute(c) }
    }

    private val skill = mapOf(
        "id" to "polite", "name" to "Polite replies", "description" to "Use for any customer reply",
        // the invisible mark the compiler adds to a double brace must not reach the model
        "instructions" to "Always greet first. Use {​{ name }} as the placeholder.",
    )

    @Test fun `skills are offered as tools, listed in the instructions and load their real text`() {
        val model = Script(toolCall("load_skill", mapOf("skillId" to "polite")), answer("Hello!"))
        val r = node(model).run(mapOf("prompt" to "reply", "system" to "You answer mail.", "chatModel" to chatModel, "skills" to listOf(skill)))
        assertEquals("Hello!", r.primary.single().json["answer"])
        val first = model.requests[0]
        assertTrue(first.tools.map { it.name }.containsAll(listOf("list_skills", "load_skill")))
        assertTrue(first.system!!.contains("You answer mail."))
        assertTrue(first.system!!.contains("polite: Polite replies - Use for any customer reply"))
        val loaded = model.requests[1].messages.last { it.role == Role.Tool }.text
        assertTrue(loaded.contains("Always greet first."))
        assertTrue(loaded.contains("{{ name }}"))
        assertFalse(loaded.contains("​"))
    }

    @Test fun `a skill without instructions, a disabled skill and no skills at all add nothing`() {
        val model = Script(answer("ok"))
        node(model).run(mapOf("prompt" to "x", "chatModel" to chatModel, "skills" to listOf(mapOf("id" to "empty", "name" to "Empty", "instructions" to " "), skill + mapOf("isEnabled" to false))))
        assertFalse(model.requests[0].tools.any { it.name == "load_skill" })
        assertFalse(model.requests[0].system.orEmpty().contains("skills"))
    }

    private val researcher = mapOf(
        "id" to "researcher", "name" to "Researcher", "useWhen" to "when facts are needed", "system" to "You research facts carefully.",
    )

    @Test fun `a sub-agent runs on its own with its own instructions and the parent gets its answer`() {
        val model = Script(
            toolCall("delegate_to_agent", mapOf("agentId" to "researcher", "goal" to "capital of France")),
            answer("Paris"),
            answer("It is Paris."),
        )
        val r = node(model).run(mapOf("prompt" to "capital?", "chatModel" to chatModel, "subAgents" to mapOf("maxCalls" to 3, "agents" to listOf(researcher))))
        assertEquals("It is Paris.", r.primary.single().json["answer"])
        assertTrue(model.requests[0].tools.any { it.name == "delegate_to_agent" })
        val child = model.requests[1]
        assertTrue(child.system!!.contains("You research facts carefully."))
        assertFalse(child.tools.any { it.name == "delegate_to_agent" })
        assertTrue(model.requests[2].messages.last { it.role == Role.Tool }.text.contains("Paris"))
        val meta = r.primary.single().json["_ai"] as Map<*, *>
        assertEquals("Completed", meta["outcome"])
    }

    @Test fun `model routing sends a hard task to the model the author chose, with the same credential`() {
        val main = Script(toolCall("delegate_to_agent", mapOf("agentId" to "researcher", "goal" to "g", "difficulty" to "high")), answer("done"))
        val strong = Script(answer("deep"))
        val made = mutableListOf<ModelConfig>()
        val factory = ChatModelFactory { _, cfg -> made += cfg; if (cfg.model == "gpt-strong") strong else main }
        val cfg = mapOf("agents" to listOf(researcher), "routing" to mapOf("high" to "gpt-strong"))
        val r = node(main, factory).run(mapOf("prompt" to "x", "chatModel" to chatModel, "subAgents" to cfg))
        assertEquals("done", r.primary.single().json["answer"])
        assertEquals(1, strong.requests.size)
        assertEquals(listOf("gpt-test", "gpt-strong"), made.map { it.model })
    }

    @Test fun `reasoning and tool concurrency reach the model request and are checked`() {
        val model = Script(answer("ok"))
        node(model).run(mapOf("prompt" to "x", "chatModel" to chatModel, "reasoning" to "low", "toolConcurrency" to 4))
        assertEquals(ReasoningEffort.Low, model.requests[0].reasoning?.effort)
        val off = Script(answer("ok"))
        node(off).run(mapOf("prompt" to "x", "chatModel" to chatModel))
        assertEquals(null, off.requests[0].reasoning)

        val ex = node(Script(answer("ok")))
        val bad = ex.validate(stepOf(ex.spec.id, params = mapOf("chatModel" to chatModel, "reasoning" to "extreme", "subAgents" to mapOf("agents" to listOf(researcher, researcher)))), ex.spec)
        val codes = bad.map { it.code }
        assertTrue("agent.reasoning" in codes); assertTrue("agent.sub_agent_dupe" in codes)
    }
}
