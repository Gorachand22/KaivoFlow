package com.kaivoflow.feature.flows.ai.agent

import com.kaivoflow.core.nodes.NodeCatalog
import com.kaivoflow.feature.flows.ai.AiProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Skills, sub-agents, reasoning and tool concurrency must reach the Step in both the Test Run and the published agent. */
class AgentSkillsSubAgentsCompileTest {
    private val registry = NodeCatalog.registry()
    private val cred = AgentCredentialInfo("cred-1", AiProvider.OpenAI, "")

    private val skill = AgentSkill(id = "s1", name = "Polite", description = "for replies", instructions = "Greet first. Use {{ name }}.")
    private val helper = CustomAgent(
        id = "helper", name = "Researcher", instructions = "You research.",
        tools = listOf(AgentTool(type = "device", name = "Notify", allowUnattended = true)),
    )

    private fun parent(
        skills: List<AgentSkill> = emptyList(),
        subs: SubAgentsConfig = SubAgentsConfig(),
        tools: List<AgentTool> = emptyList(),
        settings: AgentSettings = AgentSettings(),
    ) = CustomAgent(
        id = "a1", name = "Boss", credentialId = "cred-1", instructions = "Lead.", skills = skills, subAgents = subs, tools = tools, settings = settings,
        triggers = listOf(AgentTrigger(id = "t1", type = "schedule", name = "Daily", config = AgentTriggerConfig.dailyAt("09:00"))),
    )

    private fun test(a: CustomAgent, children: Map<String, CustomAgent> = emptyMap()) =
        AgentFlowCompiler.compile(a, "Lead.", "go", AiProvider.OpenAI, "m1", "cred-1", "", children)

    private fun prod(a: CustomAgent, children: Map<String, CustomAgent> = emptyMap()) = AgentProductionCompiler.compile(a, cred, children = children)

    private fun subs(vararg items: SubAgentItem, routing: Boolean = false) =
        SubAgentsConfig(maxChildren = 4, agents = items.toList(), customModelRoutingEnabled = routing, lowDifficultyModel = "cheap", highDifficultyModel = "big")

    @Test fun `skills with instructions reach the step, empty ones are left out and flagged`() {
        val empty = AgentSkill(id = "s2", name = "Empty")
        val step = test(parent(skills = listOf(skill, empty))).flow.steps.single()
        val list = step.params["skills"] as List<*>
        assertEquals(1, list.size)
        val m = list.single() as Map<*, *>
        assertEquals("s1", m["id"]); assertEquals("Polite", m["name"])
        assertFalse((m["instructions"] as String).contains("{{"))
        assertTrue(test(parent(skills = listOf(empty))).unavailableTools.any { it.contains("no instructions") })
        val r = prod(parent(skills = listOf(empty)))
        assertTrue(r.warnings.any { it.code == "skill_empty" })
        assertNull(r.flow!!.steps.single { it.type == "ai.agent" }.params["skills"])
    }

    @Test fun `a sub-agent becomes a delegate with its own tools, and the old sub_agent tool entry is not a Step tool`() {
        val item = SubAgentItem(id = "i1", agentId = "helper", name = "Researcher", useWhen = "when facts are needed")
        val legacy = AgentTool(type = "sub_agent", name = "Researcher", stepType = "flow.subflow", params = mapOf("agentId" to "helper"))
        val a = parent(subs = subs(item, routing = true), tools = listOf(legacy))
        val step = test(a, mapOf("helper" to helper)).flow.steps.single()
        assertNull("the legacy entry must not become a broken subflow tool", step.params["tools"])
        val cfg = step.params["subAgents"] as Map<*, *>
        assertEquals(4, cfg["maxCalls"])
        assertEquals(mapOf("low" to "cheap", "high" to "big"), cfg["routing"])
        val agent = (cfg["agents"] as List<*>).single() as Map<*, *>
        assertEquals("helper", agent["id"]); assertEquals("when facts are needed", agent["useWhen"])
        assertTrue((agent["system"] as String).contains("You research."))
        val childTool = (agent["tools"] as List<*>).single() as Map<*, *>
        assertEquals("device.notify", childTool["step"])
        // the real executor accepts what the compiler produced
        val exec = registry.executor("ai.agent")!!
        assertEquals(emptyList<Any>(), exec.validate(step, exec.spec))
    }

    @Test fun `test run never lets a sub-agent tool act alone, publish uses the author's consent`() {
        val item = SubAgentItem(id = "i1", agentId = "helper", name = "Researcher")
        val t = test(parent(subs = subs(item)), mapOf("helper" to helper)).flow.steps.single().params["subAgents"] as Map<*, *>
        val testTool = (((t["agents"] as List<*>).single() as Map<*, *>)["tools"] as List<*>).single() as Map<*, *>
        assertEquals(false, testTool["allowUnattended"])
        val p = prod(parent(subs = subs(item)), mapOf("helper" to helper)).flow!!.steps.single { it.type == "ai.agent" }.params["subAgents"] as Map<*, *>
        val prodTool = (((p["agents"] as List<*>).single() as Map<*, *>)["tools"] as List<*>).single() as Map<*, *>
        assertEquals(true, prodTool["allowUnattended"])
    }

    @Test fun `a sub-agent that no longer exists blocks publishing and is noted in a test`() {
        val item = SubAgentItem(id = "i1", agentId = "gone", name = "Ghost")
        val a = parent(subs = subs(item))
        val r = prod(a)
        assertNull(r.flow)
        assertTrue(r.blocking.any { it.code == "subagent_missing" })
        val t = test(a)
        assertTrue(t.unavailableTools.any { it.contains("Ghost") })
        assertNull(t.flow.steps.single().params["subAgents"])
    }

    @Test fun `a disabled sub-agent is left out`() {
        val item = SubAgentItem(id = "i1", agentId = "helper", name = "Researcher", isEnabled = false)
        assertNull(test(parent(subs = subs(item)), mapOf("helper" to helper)).flow.steps.single().params["subAgents"])
    }

    @Test fun `reasoning is off by default and concurrency is passed and range checked`() {
        val off = test(parent()).flow.steps.single()
        assertNull(off.params["reasoning"]); assertEquals(1, off.params["toolConcurrency"])
        val on = test(parent(settings = AgentSettings(reasoningEnabled = true, reasoningEffort = "High", toolCallConcurrency = 4))).flow.steps.single()
        assertEquals("high", on.params["reasoning"]); assertEquals(4, on.params["toolConcurrency"])
        val p = prod(parent(settings = AgentSettings(reasoningEnabled = true, reasoningEffort = "Low", toolCallConcurrency = 3))).flow!!.steps.single { it.type == "ai.agent" }
        assertEquals("low", p.params["reasoning"]); assertEquals(3, p.params["toolConcurrency"])
        assertTrue(prod(parent(settings = AgentSettings(toolCallConcurrency = 9))).blocking.any { it.code == "limit_concurrency" })
        assertTrue(prod(parent(settings = AgentSettings(reasoningEnabled = true, reasoningEffort = "Extreme"))).blocking.any { it.code == "reasoning_effort" })
    }

    @Test fun `skill instructions, reasoning and sub-agents survive a save and load`() {
        val item = SubAgentItem(id = "i1", agentId = "helper", name = "Researcher", useWhen = "facts")
        val a = parent(skills = listOf(skill), subs = subs(item), settings = AgentSettings(reasoningEnabled = true, reasoningEffort = "High", toolCallConcurrency = 5))
        val back = (AgentJsonCodec.decode(AgentJsonCodec.encode(a)) as AgentJsonCodec.Decoded.Ok).agent
        assertEquals("Greet first. Use {{ name }}.", back.skills.single().instructions)
        assertTrue(back.settings.reasoningEnabled); assertEquals("High", back.settings.reasoningEffort); assertEquals(5, back.settings.toolCallConcurrency)
        assertEquals("helper", back.subAgents.agents.single().agentId)
        assertNotNull(back.subAgents.agents.single().useWhen)
    }
}
