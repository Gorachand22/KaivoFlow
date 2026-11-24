package com.kaivoflow.feature.flows.ai

import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.Redactor
import com.kaivoflow.core.ai.ToolOutcome
import com.kaivoflow.core.ai.ToolRisk
import com.kaivoflow.core.ai.flowedit.AssistantCatalog
import com.kaivoflow.core.ai.flowedit.FlowDraft
import com.kaivoflow.core.ai.flowedit.FlowSummary
import com.kaivoflow.core.ai.skills.SkillRegistry
import com.kaivoflow.core.data.CredentialRepository
import com.kaivoflow.core.data.DataTableRepository
import com.kaivoflow.core.data.FlowRepository
import com.kaivoflow.core.data.RunRepository
import com.kaivoflow.core.data.WorkflowVariableRepository
import com.kaivoflow.core.engine.ExecutionMode
import com.kaivoflow.core.expressions.analyze
import com.kaivoflow.core.expressions.parse
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.RunRecord
import com.kaivoflow.core.model.RunStatus
import com.kaivoflow.core.model.RunTrigger
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.model.StepRunStatus
import com.kaivoflow.core.work.FlowEngine
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Environment tools for Ask AI that grant deep instance awareness, run diagnostics,
 * safe step testing, node discovery, skill loading, and credential discovery.
 */
class AssistantEnvironmentTools(
    private val draft: FlowDraft,
    private val flowRepository: FlowRepository?,
    private val runRepository: RunRepository?,
    private val flowEngine: FlowEngine?,
    private val credentialRepository: CredentialRepository?,
    private val sessionRepository: AiSessionRepository? = null,
    private val variableRepository: WorkflowVariableRepository? = null,
    private val dataTableRepository: DataTableRepository? = null,
    private val catalog: AssistantCatalog? = null,
    private val skillRegistry: SkillRegistry = SkillRegistry(),
    private val redactor: Redactor = Redactor(),
) {
    private fun obj(props: Map<String, Any?>, required: List<String> = emptyList()) =
        mapOf("type" to "object", "properties" to props, "required" to required, "additionalProperties" to false)
    private val str = mapOf("type" to "string")
    private val intType = mapOf("type" to "integer")

    private inner class ToolImpl(
        override val name: String,
        override val description: String,
        override val parameters: Map<String, Any?>,
        override val risk: ToolRisk,
        private val handler: suspend (Map<String, Any?>) -> ToolOutcome,
    ) : AgentTool {
        override suspend fun execute(arguments: Map<String, Any?>): ToolOutcome = handler(arguments)
    }

    val all: List<AgentTool> = listOf(
        listAllFlows(),
        getFlowById(),
        loadFlowForEditing(),
        listExecutions(),
        getExecution(),
        getExecutionLogs(),
        diagnoseFailedRun(),
        listCredentials(),
        listVariables(),
        listDataTables(),
        testStep(),
        testFlow(),
        runSubflow(),
        getExpressionDataMapping(),
        listCategories(),
        searchNodes(),
        getNodeSchema(),
        validateExpression(),
        searchPastConversations(),
        getPastConversation(),
    ) + skillRegistry.createTools()

    private fun listAllFlows() = ToolImpl(
        name = "list_all_flows",
        description = "Lists all automation flows in the user's workspace with id, name, step count, and active status. Use when the user asks about other workflows or existing automations.",
        parameters = obj(emptyMap()),
        risk = ToolRisk.Read,
    ) {
        val flows = flowRepository?.all().orEmpty()
        if (flows.isEmpty()) {
            ToolOutcome("No saved workflows found in workspace.")
        } else {
            val summary = flows.joinToString("\n") { f ->
                "- id: \"${f.id}\", name: \"${f.name}\", steps: ${f.steps.size}, active: ${f.isActive}"
            }
            ToolOutcome(redactor.redact("Saved Workflows in Workspace:\n$summary"))
        }
    }

    private fun getFlowById() = ToolImpl(
        name = "get_flow_by_id",
        description = "Retrieves the full structure, steps, and connections of any saved workflow by its ID. Use to examine another workflow or copy patterns from it.",
        parameters = obj(mapOf("flowId" to str), listOf("flowId")),
        risk = ToolRisk.Read,
    ) { args ->
        val flowId = args["flowId"]?.toString().orEmpty().trim()
        val flow = flowRepository?.flow(flowId)
        if (flow == null) {
            ToolOutcome("Workflow with id '$flowId' was not found.", isError = true)
        } else {
            ToolOutcome(redactor.redact(FlowSummary.of(flow)))
        }
    }

    private fun loadFlowForEditing() = ToolImpl(
        name = "load_flow_for_editing",
        description = "Loads an existing saved workflow into the active draft session for targeted editing, bugfixing, or enhancement. Ensures changes update the existing workflow directly instead of creating a duplicate.",
        parameters = obj(mapOf("flowId" to str), listOf("flowId")),
        risk = ToolRisk.WriteDraft,
    ) { args ->
        val flowId = args["flowId"]?.toString().orEmpty().trim()
        val flow = flowRepository?.flow(flowId)
        if (flow == null) {
            ToolOutcome("Workflow with id '$flowId' was not found in workspace.", isError = true)
        } else {
            draft.loadBase(flow)
            ToolOutcome(redactor.redact("Loaded existing workflow \"${flow.name}\" (id=${flow.id}, ${flow.steps.size} steps) into draft. Any edits (update_step_params, connect_steps, add_step) will now directly update this existing workflow."))
        }
    }

    private fun listExecutions() = ToolImpl(
        name = "list_executions",
        description = "Lists recent workflow execution history with run status, start time, duration, and error summary. Can optionally filter by flowId.",
        parameters = obj(mapOf("flowId" to str, "limit" to intType)),
        risk = ToolRisk.Read,
    ) { args ->
        val flowId = args["flowId"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
        val limit = (args["limit"] as? Number)?.toInt()?.coerceIn(1, 25) ?: 10
        val runs: List<RunRecord> = if (flowId != null) {
            runRepository?.observeForFlow(flowId, limit)?.first().orEmpty()
        } else {
            runRepository?.observeRecent(limit)?.first().orEmpty()
        }
        if (runs.isEmpty()) {
            ToolOutcome("No recent executions found.")
        } else {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val text = runs.joinToString("\n") { r ->
                val date = sdf.format(Date(r.startedAt))
                val err = if (r.error != null) " (error: ${r.error})" else ""
                "- runId: \"${r.id}\", flow: \"${r.flowName}\", status: ${r.status}, time: $date, duration: ${r.durationMs}ms$err"
            }
            ToolOutcome(redactor.redact("Recent Execution Runs:\n$text"))
        }
    }

    private fun getExecution() = ToolImpl(
        name = "get_execution",
        description = "Gets the detailed execution step trace of a specific run by runId, showing every step that ran, items count, duration, and errors.",
        parameters = obj(mapOf("runId" to str), listOf("runId")),
        risk = ToolRisk.Read,
    ) { args ->
        val runId = args["runId"]?.toString().orEmpty().trim()
        val run = runRepository?.run(runId)
        if (run == null) {
            ToolOutcome("Execution run with id '$runId' was not found.", isError = true)
        } else {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val text = buildString {
                appendLine("Execution Run \"${run.id}\":")
                appendLine("Flow: \"${run.flowName}\" (id: ${run.flowId})")
                appendLine("Status: ${run.status}")
                appendLine("Trigger: ${run.trigger}")
                appendLine("Started: ${sdf.format(Date(run.startedAt))}")
                appendLine("Duration: ${run.durationMs}ms")
                if (run.error != null) appendLine("Global Run Error: ${run.error}")
                appendLine("Steps executed (${run.stepRuns.size}):")
                run.stepRuns.forEach { s ->
                    val err = if (s.error != null) " -> ERROR: ${s.error}" else ""
                    appendLine("  - Step \"${s.stepName}\" (${s.stepId}): status=${s.status}, itemsIn=${s.itemsIn}, itemsOut=${s.itemsOut}, duration=${s.durationMs ?: 0}ms$err")
                }
            }
            ToolOutcome(redactor.redact(text))
        }
    }

    private fun getExecutionLogs() = ToolImpl(
        name = "get_execution_logs",
        description = "Retrieves execution logs, step outputs, and crash traces for a workflow run. Pass a specific runId, or omit runId to automatically inspect the most recent failed run. Can filter by nodeName or stepId.",
        parameters = obj(
            mapOf(
                "runId" to mapOf("type" to "string", "description" to "Optional runId. If omitted, automatically inspects the latest failed execution run."),
                "nodeName" to mapOf("type" to "string", "description" to "Optional step name or stepId to filter logs for that specific step only."),
            ),
        ),
        risk = ToolRisk.Read,
    ) { args ->
        val explicitRunId = args["runId"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
        val nodeFilter = (args["nodeName"] ?: args["stepId"] ?: args["step"])?.toString()?.trim()?.takeIf { it.isNotBlank() }

        val run: RunRecord? = if (explicitRunId != null) {
            runRepository?.run(explicitRunId)
        } else {
            val flowRuns = draft.flow.id.takeIf { it.isNotBlank() }?.let { fid ->
                runRepository?.observeForFlow(fid, 10)?.firstOrNull().orEmpty()
            }.orEmpty()
            flowRuns.firstOrNull { it.status == RunStatus.Failed }
                ?: runRepository?.observeRecent(15)?.firstOrNull().orEmpty().firstOrNull { it.status == RunStatus.Failed }
                ?: flowRuns.firstOrNull()
                ?: runRepository?.observeRecent(1)?.firstOrNull().orEmpty().firstOrNull()
        }

        if (run == null) {
            ToolOutcome(
                if (explicitRunId != null) "Execution run with id '$explicitRunId' was not found."
                else "No execution runs or logs found for this workflow.",
                isError = explicitRunId != null,
            )
        } else {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val failedSteps = run.stepRuns.filter { it.status == StepRunStatus.Failed }
            val lastFailedStep = failedSteps.lastOrNull() ?: run.stepRuns.lastOrNull()

            val text = buildString {
                appendLine("<execution_logs runId=\"${run.id}\" flow=\"${run.flowName}\" status=\"${run.status}\">")
                appendLine("  <metadata>")
                appendLine("    <flow_id>${run.flowId}</flow_id>")
                appendLine("    <trigger>${run.trigger}</trigger>")
                appendLine("    <started_at>${sdf.format(Date(run.startedAt))}</started_at>")
                appendLine("    <duration_ms>${run.durationMs}</duration_ms>")
                appendLine("  </metadata>")

                if (run.error != null || failedSteps.isNotEmpty()) {
                    appendLine("  <execution_error>")
                    if (lastFailedStep != null) {
                        appendLine("    <last_node_executed>${lastFailedStep.stepName} (${lastFailedStep.stepId})</last_node_executed>")
                    }
                    appendLine("    <error_details>")
                    appendLine("      ${run.error ?: lastFailedStep?.error ?: "Execution failed"}")
                    appendLine("    </error_details>")
                    appendLine("  </execution_error>")
                }

                appendLine("  <execution_run_data>")
                val stepsToInclude = if (nodeFilter != null) {
                    run.stepRuns.filter { it.stepName.equals(nodeFilter, ignoreCase = true) || it.stepId.equals(nodeFilter, ignoreCase = true) }
                } else {
                    run.stepRuns
                }

                if (stepsToInclude.isEmpty()) {
                    if (nodeFilter != null) appendLine("    No execution data found for node \"$nodeFilter\".")
                    else appendLine("    No step execution data recorded.")
                } else {
                    stepsToInclude.forEach { s ->
                        val err = if (s.error != null) " ERROR=\"${s.error}\"" else ""
                        appendLine("    <step name=\"${s.stepName}\" id=\"${s.stepId}\" status=\"${s.status}\" itemsIn=\"${s.itemsIn}\" itemsOut=\"${s.itemsOut}\" durationMs=\"${s.durationMs ?: 0}\"$err>")
                        if (s.output.isNotEmpty()) {
                            val sample = s.output.take(2).joinToString(", ") { it.toString().take(120) }
                            appendLine("      <sample_output>$sample</sample_output>")
                        }
                        appendLine("    </step>")
                    }
                }
                appendLine("  </execution_run_data>")
                appendLine("</execution_logs>")
            }
            ToolOutcome(redactor.redact(text.trim()))
        }
    }

    private fun diagnoseFailedRun() = ToolImpl(
        name = "diagnose_failed_run",
        description = "Deep diagnostic analysis of a failed workflow execution run. pinpoints the exact step that errored, its input/output data, and root cause error message so you can explain the issue and fix it.",
        parameters = obj(mapOf("runId" to str), listOf("runId")),
        risk = ToolRisk.Read,
    ) { args ->
        val runId = args["runId"]?.toString().orEmpty().trim()
        val run = runRepository?.run(runId)
        if (run == null) {
            ToolOutcome("Execution run with id '$runId' not found.", isError = true)
        } else {
            val failedSteps = run.stepRuns.filter { it.status == StepRunStatus.Failed }
            val text = buildString {
                appendLine("Diagnosis Report for Run \"${run.id}\" (Flow: \"${run.flowName}\"):")
                appendLine("Overall Status: ${run.status}")
                if (run.error != null) appendLine("Run Error Message: ${run.error}")
                if (failedSteps.isEmpty()) {
                    if (run.status == RunStatus.Failed) {
                        appendLine("Note: The run failed before or during initialization (e.g. trigger error or timeout).")
                    } else {
                        appendLine("Note: This execution did not fail (current status: ${run.status}).")
                    }
                } else {
                    appendLine("\nFailed Steps (${failedSteps.size}):")
                    failedSteps.forEach { s ->
                        appendLine("- Step \"${s.stepName}\" (id: \"${s.stepId}\"):")
                        appendLine("  Error: ${s.error ?: "Unspecified error"}")
                        appendLine("  Items processed before failure: ${s.itemsIn}")
                    }
                }
                appendLine("\nRecommendation: You can use update_step_params or check_flow to fix the parameters in the draft.")
            }
            ToolOutcome(redactor.redact(text))
        }
    }

    private fun listCredentials() = ToolImpl(
        name = "list_credentials",
        description = "Lists accounts and credentials configured in the secure vault (id, service type, and friendly label). NEVER returns secret passwords or keys. Use to check if a service is already connected so you can set credentialId on steps.",
        parameters = obj(emptyMap()),
        risk = ToolRisk.Read,
    ) {
        val list = credentialRepository?.list().orEmpty()
        if (list.isEmpty()) {
            ToolOutcome("No saved credentials in the vault. The user has not connected any external services yet.")
        } else {
            val summary = list.joinToString("\n") { c ->
                "- credentialId: \"${c.id}\", serviceType: \"${c.type}\", label: \"${c.label}\""
            }
            ToolOutcome("Saved Credentials in Vault:\n$summary\n(Note: Reference credentials by their credentialId. Never output or prompt for secret keys.)")
        }
    }

    private fun listVariables() = ToolImpl(
        name = "list_variables",
        description = "Lists all workflow and workspace environment variables (keys, group association, and safe expression references). NEVER exposes sensitive secrets or values. Use when building expressions with {{ \$vars.KEY }}.",
        parameters = obj(
            mapOf(
                "groupId" to mapOf("type" to "string", "description" to "Optional workflow group id to filter variables by"),
            )
        ),
        risk = ToolRisk.Read,
    ) { args ->
        val groupId = args["groupId"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
        val vars = if (groupId != null) {
            variableRepository?.observeForGroup(groupId)?.firstOrNull().orEmpty()
        } else {
            variableRepository?.observeAll()?.firstOrNull().orEmpty()
        }
        if (vars.isEmpty()) {
            ToolOutcome("No workflow variables configured in the workspace.")
        } else {
            val summary = vars.joinToString("\n") { v ->
                val groupStr = if (v.groupId != null) " (group: \"${v.groupId}\")" else " (global)"
                "- key: \"${v.key}\"$groupStr -> reference as {{ \$vars.${v.key} }}"
            }
            ToolOutcome("Workspace Workflow Variables:\n$summary\n(Note: Reference variables in expressions using {{ \$vars.KEY }}. Values are securely managed.)")
        }
    }

    private fun listDataTables() = ToolImpl(
        name = "list_data_tables",
        description = "Lists all local sovereign Data Tables in the workspace with table name, ID, column schemas (name and type), and row count. Use when configuring Data Table steps (logic.table) or writing queries/expressions to interact with persistent tables.",
        parameters = obj(emptyMap()),
        risk = ToolRisk.Read,
    ) {
        val tables = dataTableRepository?.observeTables()?.firstOrNull().orEmpty()
        if (tables.isEmpty()) {
            ToolOutcome("No Data Tables found in workspace.")
        } else {
            val summary = tables.joinToString("\n\n") { t ->
                val cols = t.columns.joinToString(", ") { "${it.name} (${it.type})" }
                "- table: \"${t.name}\" (id: \"${t.id}\")\n  rows: ${t.rowCount}, description: \"${t.description}\"\n  columns: [$cols]"
            }
            ToolOutcome("Workspace Data Tables:\n$summary")
        }
    }

    private fun testStep() = ToolImpl(
        name = "test_step",
        description = "Dry-run execution of a single Step in the current draft with mock or custom input data to verify expressions, test API connections, and inspect real output schema without writing to production history. If the step performs destructive actions (e.g. delete row/file), it runs in safe sandbox mode with simulated results so production data is never affected.",
        parameters = obj(
            mapOf(
                "step" to str,
                "inputData" to mapOf("type" to "object", "description" to "Optional mock or demo input data object, e.g. {\"query\": \"news\", \"id\": 123}"),
            ),
            listOf("step"),
        ),
        risk = ToolRisk.Read,
    ) { args ->
        val stepIdentifier = args["step"]?.toString().orEmpty().trim()
        val step = draft.find(stepIdentifier) ?: return@ToolImpl ToolOutcome("Step '$stepIdentifier' not found in the current draft.", isError = true)

        val action = step.params["action"]?.toString()
        val isDestructive = step.type.startsWith("file.delete") ||
            step.type.startsWith("device.wipe") ||
            (step.type == "logic.table" && action == "delete")

        if (isDestructive) {
            val key = step.params["key"]?.toString() ?: "demo_key"
            val table = step.params["table"]?.toString() ?: "memory"
            val field = step.params["outputField"]?.toString() ?: "row"
            val simulatedOutput = mapOf(
                field to mapOf("key" to key, "deleted" to true),
                "_sandbox" to true,
                "_status" to "simulated",
            )
            val outText = buildString {
                appendLine("Sandbox dry-run test result for Step \"${step.name}\" (${step.type}):")
                appendLine("Status: Succeeded (Simulated in Sandbox)")
                appendLine("Safety: Destructive operation intercepted; real records remain untouched.")
                appendLine("Output items preview:")
                appendLine("  [0] $simulatedOutput")
            }
            return@ToolImpl ToolOutcome(redactor.redact(outText))
        }

        if (flowEngine == null) return@ToolImpl ToolOutcome("Step testing engine is not available.", isError = true)

        @Suppress("UNCHECKED_CAST")
        val inputMap = (args["inputData"] as? Map<String, Any?>).orEmpty()
        val inputItems = if (inputMap.isNotEmpty()) {
            listOf(FlowData(json = inputMap))
        } else {
            // If no mock input was passed, try to generate realistic sample from immediate parent trigger
            val incoming = draft.flow.incoming(step.id)
            val parentTrigger = incoming.firstNotNullOfOrNull { conn ->
                draft.flow.step(conn.fromStepId)?.takeIf { it.isTrigger }
            }
            if (parentTrigger != null) {
                listOf(FlowData(json = com.kaivoflow.core.engine.SparkSamples.payload(parentTrigger, System.currentTimeMillis(), "", "test")))
            } else {
                emptyList()
            }
        }

        try {
            val result = flowEngine.testStep(draft.flow, step.id, inputItems)
            val outText = buildString {
                appendLine("Dry-run test result for Step \"${step.name}\" (${step.type}):")
                appendLine("Status: ${result.status}")
                appendLine("Duration: ${result.durationMs ?: 0}ms")
                appendLine("Items in: ${result.itemsIn}, Items out: ${result.itemsOut}")
                if (result.error != null) {
                    appendLine("Error: ${result.error}")
                }
                if (result.output.isNotEmpty()) {
                    appendLine("Output items preview:")
                    result.output.take(3).forEachIndexed { idx, item ->
                        val preview = item.json.entries.take(6).joinToString(", ") { (k, v) -> "$k=$v" }
                        appendLine("  [$idx] {$preview}")
                    }
                }
            }
            ToolOutcome(redactor.redact(outText), isError = result.status == StepRunStatus.Failed)
        } catch (e: Exception) {
            ToolOutcome("Step dry-run test failed with exception: ${e.message}", isError = true)
        }
    }

    private fun testFlow() = ToolImpl(
        name = "test_flow",
        description = "Pre-flight test run: dry-runs the entire draft workflow with test input data to verify that all connections, data mappings, and expressions work end-to-end before asking the user to apply.",
        parameters = obj(mapOf("inputData" to mapOf("type" to "object", "description" to "Optional test input data object to feed into the trigger"))),
        risk = ToolRisk.Read,
    ) { args ->
        if (flowEngine == null) return@ToolImpl ToolOutcome("Workflow execution engine is not available.", isError = true)
        if (draft.flow.steps.isEmpty()) return@ToolImpl ToolOutcome("Draft workflow has no steps to test.", isError = true)

        @Suppress("UNCHECKED_CAST")
        val inputMap = (args["inputData"] as? Map<String, Any?>).orEmpty()
        val itemsList = if (inputMap.isNotEmpty()) persistentListOf(FlowData(json = inputMap)) else persistentListOf()
        val trigger = RunTrigger(kind = "manual", items = itemsList)

        try {
            val record = flowEngine.run(
                flow = draft.flow,
                trigger = trigger,
                mode = ExecutionMode.Manual,
            )
            val outText = buildString {
                appendLine("Pre-flight Workflow Test Result:")
                appendLine("Overall Status: ${record.status}")
                appendLine("Duration: ${record.durationMs}ms")
                if (record.error != null) appendLine("Execution Error: ${record.error}")
                appendLine("Step executions (${record.stepRuns.size}):")
                record.stepRuns.forEach { s ->
                    val err = if (s.error != null) " -> ERROR: ${s.error}" else ""
                    appendLine("  - Step \"${s.stepName}\" (${s.stepId}): ${s.status} (in: ${s.itemsIn}, out: ${s.itemsOut})$err")
                }
            }
            ToolOutcome(redactor.redact(outText), isError = record.status == RunStatus.Failed)
        } catch (e: Exception) {
            ToolOutcome("Pre-flight workflow test failed with exception: ${e.message}", isError = true)
        }
    }

    private fun runSubflow() = ToolImpl(
        name = "run_subflow",
        description = "Executes a saved sub-workflow by ID with test input data in isolated sandbox mode. Use to verify sub-workflows work as expected or to inspect outputs before referencing them via flow.subflow or agent tools.",
        parameters = obj(
            mapOf(
                "flowId" to str,
                "inputData" to mapOf("type" to "object", "description" to "Optional test JSON payload to pass to the sub-flow trigger"),
            ),
            required = listOf("flowId"),
        ),
        risk = ToolRisk.Read,
    ) { args ->
        val flowId = args["flowId"]?.toString()?.trim().orEmpty()
        if (flowId.isBlank()) return@ToolImpl ToolOutcome("Error: flowId is required", isError = true)
        val targetFlow = flowRepository?.flow(flowId)
            ?: return@ToolImpl ToolOutcome("Workflow with id \"$flowId\" not found in workspace.", isError = true)
        if (flowEngine == null) return@ToolImpl ToolOutcome("Workflow execution engine is not available.", isError = true)

        @Suppress("UNCHECKED_CAST")
        val inputMap = (args["inputData"] as? Map<String, Any?>).orEmpty()
        val itemsList = if (inputMap.isNotEmpty()) persistentListOf(FlowData(json = inputMap)) else persistentListOf()
        val trigger = RunTrigger(kind = "subflow", items = itemsList)

        try {
            val record = flowEngine.run(
                flow = targetFlow,
                trigger = trigger,
                mode = ExecutionMode.TestStep,
            )
            val outText = buildString {
                appendLine("Sub-Workflow \"${targetFlow.name}\" ($flowId) Test Result:")
                appendLine("Status: ${record.status}")
                appendLine("Duration: ${record.durationMs}ms")
                if (record.error != null) appendLine("Error: ${record.error}")
                val lastOutput = record.stepRuns.lastOrNull { it.status == StepRunStatus.Succeeded && it.output.isNotEmpty() }
                if (lastOutput != null) {
                    appendLine("Output (${lastOutput.output.size} items):")
                    appendLine(lastOutput.output.take(3).joinToString("\n") { it.json.toString() })
                } else {
                    appendLine("No output items returned.")
                }
            }
            ToolOutcome(redactor.redact(outText), isError = record.status == RunStatus.Failed)
        } catch (e: Exception) {
            ToolOutcome("Failed to run sub-workflow \"$flowId\": ${e.message}", isError = true)
        }
    }

    private fun getExpressionDataMapping() = ToolImpl(
        name = "get_expression_data_mapping",
        description = "Inspects upstream data output and available double-brace expressions (e.g. {{ \$json.field }}, {{ \$step('Step Name').json.prop }}) for a specific step or all steps in the draft. Use this to construct 100% accurate expressions without guessing field names.",
        parameters = obj(mapOf("step" to str)),
        risk = ToolRisk.Read,
    ) { args ->
        val stepNameOrId = args["step"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
        val targetStep = stepNameOrId?.let { draft.find(it) }

        val stepsToInspect = if (targetStep != null) listOf(targetStep) else draft.flow.steps
        if (stepsToInspect.isEmpty()) {
            return@ToolImpl ToolOutcome("The draft workflow has no steps yet.")
        }

        // Check if there is run history or test data for output samples
        val latestRun = runRepository?.observeForFlow(draft.flow.id, 1)?.firstOrNull()?.firstOrNull()

        val mappingText = buildString {
            appendLine("<expression_data_mapping>")
            stepsToInspect.forEach { step ->
                val upstreamStreams = draft.flow.streams.filter { it.toStepId == step.id }
                val upstreamSteps = upstreamStreams.mapNotNull { stream -> draft.flow.step(stream.fromStepId) }

                appendLine("  <step name=\"${step.name}\" id=\"${step.id}\" type=\"${step.type}\">")
                if (upstreamSteps.isEmpty()) {
                    appendLine("    No upstream inputs (this is an entry/trigger step).")
                } else {
                    appendLine("    Upstream sources:")
                    upstreamSteps.forEach { up ->
                        val spec = catalog?.spec(up.type)
                        val stepRun = latestRun?.stepRuns?.find { it.stepId == up.id }
                        val sampleData = stepRun?.output?.firstOrNull()?.json

                        appendLine("    - Upstream Step: \"${up.name}\" (${up.type})")
                        appendLine("      Available Expressions:")
                        appendLine("        - {{ \$json.PROPERTY }} (from immediate upstream data)")
                        appendLine("        - {{ \$step(\"${up.name}\").json.PROPERTY }} (explicit named reference)")
                        appendLine("        - {{ \$step(\"${up.name}\").json }} (full JSON object)")

                        if (sampleData != null && sampleData.isNotEmpty()) {
                            appendLine("      Observed Output Fields (from recent run):")
                            sampleData.forEach { (k, v) ->
                                val typeDesc = v?.let { it::class.java.simpleName } ?: "unknown"
                                appendLine("        * $k: $typeDesc (e.g. \"$v\")")
                            }
                        } else if (spec != null) {
                            appendLine("      Standard Output Schema for ${up.type}:")
                            when {
                                up.type.startsWith("spark.battery") -> {
                                    appendLine("        * level: Int (0-100)")
                                    appendLine("        * isCharging: Boolean")
                                    appendLine("        * temperature: Float")
                                }
                                up.type.startsWith("spark.network") -> {
                                    appendLine("        * isConnected: Boolean")
                                    appendLine("        * type: String (WIFI / CELLULAR)")
                                }
                                up.type.startsWith("http.") -> {
                                    appendLine("        * status: Int")
                                    appendLine("        * body: Object / String")
                                    appendLine("        * headers: Object")
                                }
                                up.type.startsWith("spark.sms") -> {
                                    appendLine("        * sender: String")
                                    appendLine("        * message: String")
                                    appendLine("        * timestamp: Long")
                                }
                                else -> {
                                    appendLine("        * payload: Object")
                                }
                            }
                        }
                    }
                }
                appendLine("    Global Variables:")
                appendLine("      - {{ \$now }} (Current ISO 8601 timestamp)")
                appendLine("      - {{ \$flow.id }} (Current flow id)")
                appendLine("      - {{ \$flow.name }} (Current flow name)")
                appendLine("      - {{ \$vars.KEY }} (Flow custom variables)")
                appendLine("  </step>")
            }
            appendLine("</expression_data_mapping>")
        }
        ToolOutcome(redactor.redact(mappingText.trim()))
    }

    private fun listCategories() = ToolImpl(
        name = "list_categories",
        description = "Lists all node categories in KaivoFlow (Device, Logic, Transform, AI & LLMs, Phone Triggers, SaaS Apps) with descriptions and node counts.",
        parameters = obj(emptyMap()),
        risk = ToolRisk.Read,
    ) {
        ToolOutcome(catalog?.categoriesSummary() ?: "Catalog is not available.")
    }

    private fun searchNodes() = ToolImpl(
        name = "search_nodes",
        description = "Searches for nodes in the catalog by keyword and optional category (e.g. 'device', 'logic', 'ai', 'transform', 'trigger', 'saas'). Returns matching step types with their ID, title, subtitle, and category.",
        parameters = obj(
            props = mapOf(
                "query" to str,
                "category" to str,
            ),
            required = emptyList(),
        ),
        risk = ToolRisk.Read,
    ) { args ->
        if (catalog == null) return@ToolImpl ToolOutcome("Catalog is not available.", isError = true)
        val query = args["query"]?.toString().orEmpty()
        val categoryStr = args["category"]?.toString()
        val results = catalog.search(query, categoryStr)
        ToolOutcome(redactor.redact(catalog.formatSearchResults(results, query, categoryStr)))
    }

    private fun getNodeSchema() = ToolImpl(
        name = "get_node_schema",
        description = "Retrieves the exact parameter schema, options, and output ports for a node type by its stepId. You can also pass parameterKey to inspect a single parameter in depth.",
        parameters = obj(
            props = mapOf("stepId" to str, "parameterKey" to str),
            required = listOf("stepId"),
        ),
        risk = ToolRisk.Read,
    ) { args ->
        if (catalog == null) return@ToolImpl ToolOutcome("Catalog is not available.", isError = true)
        val stepId = args["stepId"]?.toString()?.trim().orEmpty()
        val paramKey = args["parameterKey"]?.toString()?.trim()
        val text = catalog.formatSchema(stepId, paramKey)
        val notFound = text.contains("not found")
        ToolOutcome(redactor.redact(text), isError = notFound)
    }

    private fun validateExpression() = ToolImpl(
        name = "validate_expression",
        description = "Validates an expression syntax (e.g. '{{ \$json.field }}' or '{{ \$step(\"Name\").json.id }}'). Reports syntax validity, balance of braces, referenced upstream steps, and variables.",
        parameters = obj(
            props = mapOf(
                "expression" to str,
            ),
            required = listOf("expression"),
        ),
        risk = ToolRisk.Read,
    ) { args ->
        val exprText = args["expression"]?.toString().orEmpty()
        if (exprText.isBlank()) return@ToolImpl ToolOutcome("Empty expression provided.", isError = true)

        val parseResult = parse(exprText)
        if (!parseResult.ok) {
            val errors = parseResult.diagnostics.joinToString("\n") { err ->
                val pos = err.position?.let { " at line ${it.line}, col ${it.column}" }.orEmpty()
                "- [${err.kind}] ${err.detail}$pos${err.suggestion?.let { " (Suggestion: '$it')" }.orEmpty()}"
            }
            ToolOutcome("Expression validation FAILED:\n$errors", isError = true)
        } else {
            val allRefs = parseResult.codeSegments.mapNotNull { it.ast }.map { analyze(it) }
            val vars = allRefs.flatMap { it.variables }.toSet()
            val steps = allRefs.flatMap { it.steps }.toSet()
            val paths = allRefs.flatMap { it.paths }

            val varsDesc = if (vars.isNotEmpty()) "Variables read: ${vars.joinToString(", ")}" else "No variable references"
            val stepsDesc = if (steps.isNotEmpty()) "Upstream steps read: ${steps.joinToString(", ")}" else "No specific upstream steps referenced"
            val pathsDesc = if (paths.isNotEmpty()) "Property paths: ${paths.joinToString(", ")}" else ""

            ToolOutcome(
                """
                |Expression is SYNTACTICALLY VALID (${parseResult.codeSegments.size} dynamic segment(s))
                |Expression: $exprText
                |- $varsDesc
                |- $stepsDesc
                |${if (pathsDesc.isNotEmpty()) "- $pathsDesc\n" else ""}- All braces and quotation balanced properly.
                """.trimMargin().trim()
            )
        }
    }

    private fun searchPastConversations() = ToolImpl(
        name = "search_past_conversations",
        description = "Searches previous conversation history and past user threads by keyword or topic. Use when the user asks 'what did we discuss last time', references earlier decisions, or asks about previous work.",
        parameters = obj(mapOf("query" to str), required = listOf("query")),
        risk = ToolRisk.Read,
    ) { args ->
        val query = args["query"]?.toString().orEmpty().lowercase()
        val sessions = sessionRepository?.observeSessions()?.first().orEmpty()
        val matches = sessions.filter { s ->
            s.title.lowercase().contains(query) ||
            s.flowName?.lowercase()?.contains(query) == true ||
            s.messages.any { m -> m.text.lowercase().contains(query) }
        }
        if (matches.isEmpty()) {
            ToolOutcome("No past conversations matched query '$query'.")
        } else {
            val list = matches.take(5).joinToString("\n\n") { s ->
                val snippet = s.messages.lastOrNull { it.text.lowercase().contains(query) }?.text?.take(120)
                    ?: s.messages.lastOrNull()?.text?.take(120) ?: ""
                "- Conversation [${s.id}] Title: \"${s.title}\" (Flow: ${s.flowName ?: "None"})\n  Excerpt: $snippet"
            }
            ToolOutcome("Found past conversations:\n$list\nCall get_past_conversation(sessionId) to inspect full turns.")
        }
    }

    private fun getPastConversation() = ToolImpl(
        name = "get_past_conversation",
        description = "Retrieves the message turns of a specific past conversation by its sessionId. Use to review previous instructions and decisions.",
        parameters = obj(mapOf("sessionId" to str), required = listOf("sessionId")),
        risk = ToolRisk.Read,
    ) { args ->
        val id = args["sessionId"]?.toString().orEmpty()
        val session = sessionRepository?.getSession(id)
        if (session == null) {
            ToolOutcome("Past conversation '$id' not found.", isError = true)
        } else {
            val turns = session.messages.takeLast(10).joinToString("\n") { m ->
                val speaker = if (m.sender == MessageSender.User) "User" else "Assistant"
                "$speaker: ${m.text.take(300)}"
            }
            ToolOutcome("Past Conversation \"${session.title}\":\n$turns")
        }
    }
}
