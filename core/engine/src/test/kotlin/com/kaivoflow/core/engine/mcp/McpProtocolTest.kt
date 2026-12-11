package com.kaivoflow.core.engine.mcp

import com.kaivoflow.core.model.ParamJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpProtocolTest {
    private class Host : McpHost {
        val ran = mutableListOf<Pair<String, Map<String, Any?>>>()
        override suspend fun workflows() = listOf(
            McpWorkflow("w1", "Battery alert", "Warns when the battery is low", "spark.battery", listOf("Battery Low", "Notify")),
            McpWorkflow("w2", "Send SMS", "Texts a number", "spark.manual", listOf("Start", "SMS")),
        )
        override suspend fun execute(workflowId: String, inputs: Map<String, Any?>): McpRunResult {
            ran += workflowId to inputs
            return McpRunResult("Succeeded", "run-1", listOf(mapOf("ok" to true)), null, 12)
        }
    }

    private fun obj(text: String?) = (ParamJson.parse(text!!) as ParamJson.Parsed.Ok).value as Map<*, *>
    private fun res(text: String?) = obj(text)["result"] as Map<*, *>
    private fun toolText(text: String?) = obj(((res(text)["content"] as List<*>).single() as Map<*, *>)["text"] as String)

    @Test fun `initialize names the server and agrees on a protocol version`() = runBlocking {
        val p = McpProtocol(Host())
        val r = res(p.handle("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}"""))
        assertEquals("2025-03-26", r["protocolVersion"])
        assertEquals("KaivoFlow", (r["serverInfo"] as Map<*, *>)["name"])
        val unknown = res(p.handle("""{"jsonrpc":"2.0","id":2,"method":"initialize","params":{"protocolVersion":"1999-01-01"}}"""))
        assertEquals(McpProtocol.SUPPORTED_VERSIONS.first(), unknown["protocolVersion"])
    }

    @Test fun `notifications get no answer and unknown methods get a JSON-RPC error`() = runBlocking {
        val p = McpProtocol(Host())
        assertNull(p.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        val err = obj(p.handle("""{"jsonrpc":"2.0","id":3,"method":"nope"}"""))["error"] as Map<*, *>
        assertEquals(-32601L, (err["code"] as Number).toLong())
        val bad = obj(p.handle("not json"))["error"] as Map<*, *>
        assertEquals(-32700L, (bad["code"] as Number).toLong())
    }

    @Test fun `the three tools are listed with input schemas`() = runBlocking {
        val tools = res(McpProtocol(Host()).handle("""{"jsonrpc":"2.0","id":4,"method":"tools/list"}"""))["tools"] as List<*>
        assertEquals(listOf("search_workflows", "get_workflow_details", "execute_workflow"), tools.map { (it as Map<*, *>)["name"] })
        assertTrue(tools.all { (it as Map<*, *>)["inputSchema"] is Map<*, *> })
    }

    @Test fun `search filters by words and execute runs only an available workflow`() = runBlocking {
        val host = Host()
        val p = McpProtocol(host)
        val found = toolText(p.handle("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"search_workflows","arguments":{"query":"battery"}}}"""))
        assertEquals(1L, (found["count"] as Number).toLong())
        val ran = toolText(p.handle("""{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"execute_workflow","arguments":{"workflowId":"w1","inputs":{"level":12}}}}"""))
        assertEquals("Succeeded", ran["status"])
        assertEquals(listOf("w1" to mapOf<String, Any?>("level" to 12L)), host.ran)
        // a workflow that is not available is refused and nothing runs
        val refused = p.handle("""{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"execute_workflow","arguments":{"workflowId":"secret"}}}""")
        assertEquals(true, res(refused)["isError"])
        assertEquals(1, host.ran.size)
    }

    @Test fun `details describe the trigger and steps`() = runBlocking {
        val d = toolText(McpProtocol(Host()).handle("""{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"get_workflow_details","arguments":{"workflowId":"w2"}}}"""))
        assertEquals("spark.manual", d["trigger"])
        assertEquals(listOf("Start", "SMS"), d["steps"])
    }
}
