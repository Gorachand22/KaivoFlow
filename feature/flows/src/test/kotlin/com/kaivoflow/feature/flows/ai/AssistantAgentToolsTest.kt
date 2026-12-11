package com.kaivoflow.feature.flows.ai

import com.kaivoflow.core.ai.ToolRisk
import com.kaivoflow.feature.flows.ai.agent.AgentRepository
import com.kaivoflow.feature.flows.ai.agent.CustomAgent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantAgentToolsTest {
    private class Repo : AgentRepository {
        val state = MutableStateFlow<List<CustomAgent>>(emptyList())
        override fun observeAgents(): Flow<List<CustomAgent>> = state
        override suspend fun agentById(id: String) = state.value.firstOrNull { it.id == id }
        override suspend fun saveAgent(agent: CustomAgent) {
            state.value = state.value.filterNot { it.id == agent.id } + agent.copy(updatedAt = System.currentTimeMillis())
        }
        override suspend fun deleteAgent(id: String) { state.value = state.value.filterNot { it.id == id } }
        override suspend fun duplicateAgent(id: String): CustomAgent? = null
    }

    private val repo = Repo()
    private val tools = AssistantAgentTools(agents = repo, flows = null, tester = null).all.associateBy { it.name }
    private val instructions = "You are a polite support agent. Answer billing questions in two short sentences, and escalate refunds."

    @Test fun `the agent tools exist with honest risks`() {
        assertEquals(setOf("list_agents", "get_agent", "agent_capabilities", "create_agent", "update_agent", "test_agent"), tools.keys)
        assertEquals(ToolRisk.Read, tools.getValue("list_agents").risk)
        assertEquals(ToolRisk.WritePersist, tools.getValue("create_agent").risk)
        assertEquals(ToolRisk.ExternalEffect, tools.getValue("test_agent").risk)
    }

    @Test fun `create refuses placeholder instructions and builds a real agent`() = runBlocking {
        val refused = tools.getValue("create_agent").execute(mapOf("name" to "Bot", "instructions" to "Be helpful."))
        assertTrue(refused.isError)
        assertTrue(repo.state.value.isEmpty())

        val made = tools.getValue("create_agent").execute(
            mapOf(
                "name" to "Billing Helper",
                "instructions" to instructions,
                "tools" to listOf(
                    mapOf("type" to "http", "name" to "Invoice API", "useWhen" to "to look up an invoice"),
                    mapOf("type" to "workflow", "name" to "Refund", "useWhen" to "to start a refund"),
                    mapOf("type" to "teleport", "name" to "Nope", "useWhen" to "never"),
                ),
                "skills" to listOf(mapOf("name" to "Refunds", "description" to "When a refund is asked", "instructions" to "Check the order first.")),
                "settings" to mapOf("maxIterations" to 500),
            ),
        )
        assertFalse(made.isError)
        val agent = repo.state.value.single()
        assertEquals("Billing Helper", agent.name)
        // The workflow tool without a flowId and the unknown type are skipped with a note, not saved broken.
        assertEquals(listOf("http"), agent.tools.map { it.type })
        assertTrue(made.text.contains("needs a flowId"))
        assertTrue(made.text.contains("not supported"))
        assertEquals(1, agent.skills.size)
        assertEquals(50, agent.settings.maxIterations)
    }

    @Test fun `update changes only what is passed and get shows it`() = runBlocking {
        repo.saveAgent(CustomAgent(id = "a1", name = "Helper", instructions = instructions))
        val r = tools.getValue("update_agent").execute(
            mapOf(
                "agentId" to "a1",
                "addTools" to listOf(mapOf("type" to "workflow", "name" to "Refund", "useWhen" to "refunds", "flowId" to "f9")),
                "webSearch" to true,
            ),
        )
        assertFalse(r.isError)
        val a = repo.state.value.single()
        assertEquals(instructions, a.instructions)
        assertEquals("flow.subflow", a.tools.single().stepType)
        assertEquals("f9", a.tools.single().params["flowId"])
        assertTrue(a.webSearchEnabled)
        val shown = tools.getValue("get_agent").execute(mapOf("agentId" to "a1")).text
        assertTrue(shown.contains("flowId: \"f9\""))
        assertTrue(tools.getValue("update_agent").execute(mapOf("agentId" to "missing")).isError)
    }
}
