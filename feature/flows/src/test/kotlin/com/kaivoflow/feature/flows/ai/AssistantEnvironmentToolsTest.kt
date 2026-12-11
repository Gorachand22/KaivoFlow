package com.kaivoflow.feature.flows.ai

import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.flowedit.AssistantCatalog
import com.kaivoflow.core.ai.flowedit.FlowDraft
import com.kaivoflow.core.data.CredentialRepository
import com.kaivoflow.core.data.DataTableRepository
import com.kaivoflow.core.data.FlowRepository
import com.kaivoflow.core.data.FlowSummary
import com.kaivoflow.core.data.RunRepository
import com.kaivoflow.core.data.WorkflowVariableRepository
import com.kaivoflow.core.model.CredentialItem
import com.kaivoflow.core.model.CredentialRef
import com.kaivoflow.core.model.DataTable
import com.kaivoflow.core.model.DataTableColumn
import com.kaivoflow.core.model.Flow
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus
import com.kaivoflow.core.model.StepNode
import com.kaivoflow.core.model.StepRun
import com.kaivoflow.core.model.StepRunStatus
import com.kaivoflow.core.model.WorkflowVariable
import com.kaivoflow.core.nodes.CatalogAliases
import com.kaivoflow.core.nodes.NodeCatalog
import com.kaivoflow.core.work.FlowEngine
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.Flow as CoroutineFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantEnvironmentToolsTest {

    private val catalog = AssistantCatalog(NodeCatalog.registry(), CatalogAliases.renames)
    private val redactor = Redactor()

    private val sampleFlow = Flow(
        id = "flow-123",
        name = "Battery Monitor",
        steps = persistentListOf(
            StepNode(id = "s1", type = "spark.manual", name = "Manual Trigger"),
            StepNode(id = "s2", type = "device.notify", name = "Send Alert", params = persistentMapOf("title" to "Low Battery", "body" to "Charge now")),
        ),
    )

    private val fakeFlowRepo = object : FlowRepository {
        override fun observeSummaries(): CoroutineFlow<List<FlowSummary>> = flowOf(emptyList())
        override fun observeFlow(id: String): CoroutineFlow<Flow?> = flowOf(if (id == sampleFlow.id) sampleFlow else null)
        override suspend fun flow(id: String): Flow? = if (id == sampleFlow.id) sampleFlow else null
        override suspend fun all(): List<Flow> = listOf(sampleFlow)
        override suspend fun save(flow: Flow) {}
        override suspend fun delete(id: String) {}
        override suspend fun duplicate(id: String): Flow? = null
        override suspend fun setFavorite(id: String, favorite: Boolean) {}
        override suspend fun createEmpty(name: String, groupId: String?): Flow = sampleFlow
        override suspend fun recordRun(flowId: String, status: RunStatus, at: Long) {}
        override suspend fun updateGroup(id: String, groupId: String?) {}
    }

    private val sampleRun = RunRecord(
        id = "run-999",
        flowId = sampleFlow.id,
        flowName = sampleFlow.name,
        status = RunStatus.Failed,
        startedAt = 1700000000000L,
        finishedAt = 1700000005000L,
        error = "Step Send Alert encountered 401 Unauthorized",
        stepRuns = persistentListOf(
            StepRun(stepId = "s1", stepName = "Manual Trigger", status = StepRunStatus.Succeeded, startedAt = 1700000000000L, finishedAt = 1700000001000L, itemsOut = 1),
            StepRun(stepId = "s2", stepName = "Send Alert", status = StepRunStatus.Failed, startedAt = 1700000001000L, finishedAt = 1700000005000L, itemsIn = 1, error = "Invalid token: secret_api_key_123"),
        ),
    )

    private val fakeRunRepo = object : RunRepository {
        override fun observeRecent(limit: Int): CoroutineFlow<List<RunRecord>> = flowOf(listOf(sampleRun))
        override fun observeForFlow(flowId: String, limit: Int): CoroutineFlow<List<RunRecord>> = flowOf(listOf(sampleRun))
        override suspend fun save(run: RunRecord) {}
        override suspend fun run(id: String): RunRecord? = if (id == sampleRun.id) sampleRun else null
        override suspend fun clear() {}
        override suspend fun pruneOlderThan(days: Int) {}
    }

    private val fakeCredRepo = object : CredentialRepository {
        override fun observeCredentials(): CoroutineFlow<List<CredentialItem>> = flowOf(emptyList())
        override fun observeRefs(): CoroutineFlow<List<CredentialRef>> = flowOf(emptyList())
        override suspend fun list(): List<CredentialRef> = listOf(
            CredentialRef(id = "cred-tg-1", type = "telegramApi", label = "My Telegram Bot"),
            CredentialRef(id = "cred-oa-1", type = "openAiApi", label = "Work OpenAI Key"),
        )
        override suspend fun resolve(ref: String): Map<String, String> = emptyMap()
        override suspend fun getFields(id: String): Map<String, String>? = null
        override suspend fun save(id: String?, type: String, label: String, fields: Map<String, String>): String = "id"
        override suspend fun delete(id: String) {}
    }

    private val sampleSession = AiSession(
        id = "session-1",
        title = "Telegram Notification Setup",
        flowId = sampleFlow.id,
        flowName = sampleFlow.name,
        messages = listOf(
            AiChatMessage(sender = MessageSender.User, text = "Add Telegram alert node"),
            AiChatMessage(sender = MessageSender.Assistant, text = "Added Telegram alert step connected to trigger."),
        ),
    )

    private val fakeSessionRepo = object : AiSessionRepository {
        override fun observeSessions(): CoroutineFlow<List<AiSession>> = flowOf(listOf(sampleSession))
        override suspend fun getSession(id: String): AiSession? = if (id == sampleSession.id) sampleSession else null
        override suspend fun saveSession(session: AiSession) {}
        override suspend fun deleteSession(id: String) {}
        override suspend fun clearAll() {}
    }

    private val fakeVarRepo = object : WorkflowVariableRepository {
        override fun observeAll(): CoroutineFlow<List<WorkflowVariable>> = flowOf(
            listOf(
                WorkflowVariable(id = "v1", key = "BASE_API_URL", value = "https://api.test.com"),
                WorkflowVariable(id = "v2", key = "ALERT_EMAIL", value = "admin@test.com", groupId = "ops-group"),
            )
        )
        override fun observeForGroup(groupId: String): CoroutineFlow<List<WorkflowVariable>> = flowOf(
            listOf(WorkflowVariable(id = "v2", key = "ALERT_EMAIL", value = "admin@test.com", groupId = groupId))
        )
        override suspend fun save(variable: WorkflowVariable) {}
        override suspend fun delete(id: String) {}
        override suspend fun resolveVariables(groupId: String?): Map<String, String> =
            mapOf("BASE_API_URL" to "https://api.test.com")
    }

    private val fakeTableRepo = object : DataTableRepository {
        override fun observeTables(): CoroutineFlow<List<DataTable>> = flowOf(
            listOf(
                DataTable(
                    id = "tbl-1",
                    name = "Subscribers",
                    description = "Active push notification subscribers",
                    columns = listOf(
                        DataTableColumn(id = "c1", name = "user_id", type = "string"),
                        DataTableColumn(id = "c2", name = "subscribed_at", type = "number"),
                    ),
                    rowCount = 42,
                )
            )
        )
        override suspend fun tableById(id: String): DataTable? = null
        override suspend fun createTable(name: String, description: String, columns: List<DataTableColumn>): String = "tbl-1"
        override suspend fun deleteTable(id: String) {}
        override fun observeRows(tableId: String): CoroutineFlow<List<com.kaivoflow.core.model.DataTableRow>> = flowOf(emptyList())
        override suspend fun rowsForTable(tableId: String): List<com.kaivoflow.core.model.DataTableRow> = emptyList()
        override suspend fun insertRow(tableId: String, data: Map<String, Any?>): String = "row-1"
        override suspend fun deleteRow(rowId: String) {}
    }

    private fun tools(
        flowEngine: FlowEngine? = null,
        draft: FlowDraft = FlowDraft(sampleFlow, sampleFlow, { "id" }, { 1000L }),
    ): List<com.kaivoflow.core.ai.AgentTool> {
        return AssistantEnvironmentTools(
            draft = draft,
            flowRepository = fakeFlowRepo,
            runRepository = fakeRunRepo,
            flowEngine = flowEngine,
            credentialRepository = fakeCredRepo,
            sessionRepository = fakeSessionRepo,
            variableRepository = fakeVarRepo,
            dataTableRepository = fakeTableRepo,
            catalog = catalog,
            redactor = redactor,
        ).all
    }

    @Test
    fun `list_all_flows returns saved workflows`() = runBlocking {
        val tool = tools().first { it.name == "list_all_flows" }
        val result = tool.execute(emptyMap())
        assertFalse(result.isError)
        assertTrue(result.text.contains("Battery Monitor"))
        assertTrue(result.text.contains("flow-123"))
    }

    @Test
    fun `get_flow_by_id returns flow details when found and error when missing`() = runBlocking {
        val tool = tools().first { it.name == "get_flow_by_id" }
        val found = tool.execute(mapOf("flowId" to sampleFlow.id))
        assertFalse(found.isError)
        assertTrue(found.text.contains("Battery Monitor"))
        assertTrue(found.text.contains("Send Alert"))

        val missing = tool.execute(mapOf("flowId" to "missing-flow"))
        assertTrue(missing.isError)
    }

    @Test
    fun `list_executions returns recent runs`() = runBlocking {
        val tool = tools().first { it.name == "list_executions" }
        val result = tool.execute(emptyMap())
        assertFalse(result.isError)
        assertTrue(result.text.contains("run-999"))
        assertTrue(result.text.contains("Battery Monitor"))
        assertTrue(result.text.contains("Failed"))
    }

    @Test
    fun `get_execution returns step execution trace`() = runBlocking {
        val tool = tools().first { it.name == "get_execution" }
        val result = tool.execute(mapOf("runId" to sampleRun.id))
        assertFalse(result.isError)
        assertTrue(result.text.contains("run-999"))
        assertTrue(result.text.contains("Send Alert"))
        assertTrue(result.text.contains("Invalid token"))
    }

    @Test
    fun `diagnose_failed_run isolates the failed step and its root cause`() = runBlocking {
        val tool = tools().first { it.name == "diagnose_failed_run" }
        val result = tool.execute(mapOf("runId" to sampleRun.id))
        assertFalse(result.isError)
        assertTrue(result.text.contains("Diagnosis Report for Run \"run-999\""))
        assertTrue(result.text.contains("Step \"Send Alert\""))
        assertTrue(result.text.contains("Invalid token"))
    }

    @Test
    fun `list_credentials returns account list without secrets`() = runBlocking {
        val tool = tools().first { it.name == "list_credentials" }
        val result = tool.execute(emptyMap())
        assertFalse(result.isError)
        assertTrue(result.text.contains("My Telegram Bot"))
        assertTrue(result.text.contains("telegramApi"))
        assertTrue(result.text.contains("Work OpenAI Key"))
        assertFalse(result.text.contains("sk-"))
    }

    @Test
    fun `list_categories returns categories with counts`() = runBlocking {
        val tool = tools().first { it.name == "list_categories" }
        val result = tool.execute(emptyMap())
        assertFalse(result.isError)
        assertTrue(result.text.contains("Category 'Device'"))
        assertTrue(result.text.contains("Category 'Logic'"))
        assertTrue(result.text.contains("Category 'Ai'"))
    }

    @Test
    fun `search_nodes finds steps by query and category`() = runBlocking {
        val tool = tools().first { it.name == "search_nodes" }
        val result = tool.execute(mapOf("query" to "battery"))
        assertFalse(result.isError)
        assertTrue(result.text.contains("spark.battery") || result.text.contains("device.battery"))

        val catResult = tool.execute(mapOf("category" to "device"))
        assertFalse(catResult.isError)
        assertTrue(catResult.text.contains("category: Device", ignoreCase = true))
    }

    @Test
    fun `get_node_schema returns parameter specs for step`() = runBlocking {
        val tool = tools().first { it.name == "get_node_schema" }
        val result = tool.execute(mapOf("stepId" to "device.notify"))
        assertFalse(result.isError)
        assertTrue(result.text.contains("Node Schema for 'device.notify'"))
        assertTrue(result.text.contains("title"))
        assertTrue(result.text.contains("body"))

        val missing = tool.execute(mapOf("stepId" to "unknown.fake.node"))
        assertTrue(missing.isError)
    }

    @Test
    fun `list_skills and load_skill load instructions on demand`() = runBlocking {
        val listTool = tools().first { it.name == "list_skills" }
        val listResult = listTool.execute(emptyMap())
        assertFalse(listResult.isError)
        assertTrue(listResult.text.contains("workflow-builder"))
        assertTrue(listResult.text.contains("device-automation"))

        val loadTool = tools().first { it.name == "load_skill" }
        val loadResult = loadTool.execute(mapOf("skillId" to "workflow-builder"))
        assertFalse(loadResult.isError)
        assertTrue(loadResult.text.contains("Loaded skill 'Workflow Builder'"))
        assertTrue(loadResult.text.contains("exactly ONE Trigger"))

        val exprSkill = loadTool.execute(mapOf("skillId" to "expression-syntax"))
        assertFalse(exprSkill.isError)
        assertTrue(exprSkill.text.contains("Expressions go inside double braces"))
        assertTrue(exprSkill.text.contains("\$json"))
    }

    @Test
    fun `validate_expression validates syntax and identifies references`() = runBlocking {
        val tool = tools().first { it.name == "validate_expression" }

        // Valid expression with $json
        val valid1 = tool.execute(mapOf("expression" to "{{ \$json.user.age > 18 }}"))
        assertFalse(valid1.isError)
        assertTrue(valid1.text.contains("SYNTACTICALLY VALID"))
        assertTrue(valid1.text.contains("\$json"))

        // Valid expression with named step
        val valid2 = tool.execute(mapOf("expression" to "{{ \$step(\"Battery Monitor\").json.level <= 15 }}"))
        assertFalse(valid2.isError)
        assertTrue(valid2.text.contains("SYNTACTICALLY VALID"))
        assertTrue(valid2.text.contains("Battery Monitor"))

        // Malformed expression with missing closing braces
        val invalid = tool.execute(mapOf("expression" to "{{ \$json.user.name"))
        assertTrue(invalid.isError)
        assertTrue(invalid.text.contains("FAILED"))
    }

    @Test
    fun `search_past_conversations finds threads by query`() = runBlocking {
        val tool = tools().first { it.name == "search_past_conversations" }
        val found = tool.execute(mapOf("query" to "telegram"))
        assertFalse(found.isError)
        assertTrue(found.text.contains("Telegram Notification Setup"))
        assertTrue(found.text.contains("session-1"))

        val missing = tool.execute(mapOf("query" to "nonexistent_topic"))
        assertFalse(missing.isError)
        assertTrue(missing.text.contains("No past conversations matched"))
    }

    @Test
    fun `get_past_conversation retrieves message turns`() = runBlocking {
        val tool = tools().first { it.name == "get_past_conversation" }
        val result = tool.execute(mapOf("sessionId" to "session-1"))
        assertFalse(result.isError)
        assertTrue(result.text.contains("Telegram Notification Setup"))
        assertTrue(result.text.contains("Add Telegram alert node"))

        val missing = tool.execute(mapOf("sessionId" to "session-missing"))
        assertTrue(missing.isError)
    }

    @Test
    fun `get_execution_logs returns structured XML with execution_error and execution_run_data`() = runBlocking {
        val tool = tools().first { it.name == "get_execution_logs" }
        val result = tool.execute(mapOf("runId" to sampleRun.id))
        assertFalse(result.isError)
        assertTrue(result.text.contains("<execution_logs runId=\"run-999\""))
        assertTrue(result.text.contains("<execution_error>"))
        assertTrue(result.text.contains("<last_node_executed>Send Alert (s2)</last_node_executed>"))
        assertTrue(result.text.contains("<error_details>"))
        assertTrue(result.text.contains("Invalid token"))
        assertTrue(result.text.contains("<execution_run_data>"))
        assertTrue(result.text.contains("<step name=\"Manual Trigger\""))
        assertTrue(result.text.contains("<step name=\"Send Alert\""))
    }

    @Test
    fun `get_execution_logs without runId auto-resolves to latest failed run`() = runBlocking {
        val tool = tools().first { it.name == "get_execution_logs" }
        val result = tool.execute(emptyMap())
        assertFalse(result.isError)
        assertTrue(result.text.contains("<execution_logs runId=\"run-999\""))
        assertTrue(result.text.contains("<execution_error>"))
    }

    @Test
    fun `get_execution_logs with nodeName filters to specific step`() = runBlocking {
        val tool = tools().first { it.name == "get_execution_logs" }
        val result = tool.execute(mapOf("runId" to sampleRun.id, "nodeName" to "Send Alert"))
        assertFalse(result.isError)
        assertTrue(result.text.contains("<step name=\"Send Alert\""))
        assertFalse(result.text.contains("<step name=\"Manual Trigger\""))
    }

    @Test
    fun `list_variables returns variable keys and safe expression references`() = runBlocking {
        val tool = tools().first { it.name == "list_variables" }
        val result = tool.execute(emptyMap())
        assertFalse(result.isError)
        assertTrue(result.text.contains("BASE_API_URL"))
        assertTrue(result.text.contains("{{ \$vars.BASE_API_URL }}"))
        assertTrue(result.text.contains("ALERT_EMAIL"))
        assertTrue(result.text.contains("{{ \$vars.ALERT_EMAIL }}"))
    }

    @Test
    fun `list_data_tables returns table schema and columns`() = runBlocking {
        val tool = tools().first { it.name == "list_data_tables" }
        val result = tool.execute(emptyMap())
        assertFalse(result.isError)
        assertTrue(result.text.contains("Subscribers"))
        assertTrue(result.text.contains("user_id (string)"))
        assertTrue(result.text.contains("subscribed_at (number)"))
        assertTrue(result.text.contains("rows: 42"))
    }

    @Test
    fun `test_step with destructive action simulates safely in sandbox`() = runBlocking {
        val destructiveFlow = Flow(
            id = "flow-del",
            name = "Table Cleanup",
            steps = persistentListOf(
                StepNode(
                    id = "del1",
                    type = "logic.table",
                    name = "Delete Old Row",
                    params = persistentMapOf("action" to "delete", "table" to "Subscribers", "key" to "user_99"),
                )
            ),
        )
        val draft = FlowDraft(destructiveFlow, destructiveFlow, { "id" }, { 1000L })
        val tool = tools(draft = draft).first { it.name == "test_step" }
        val result = tool.execute(mapOf("step" to "del1"))
        assertFalse(result.isError)
        // never run for real in a test: the report says it was simulated and what it would have done
        assertTrue(result.text.contains("simulated"))
        assertTrue(result.text.contains("action=delete") && result.text.contains("table=Subscribers"))
    }
}
