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
import com.kaivoflow.core.data.FlowRepository
import com.kaivoflow.core.data.RunRepository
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
        listExecutions(),
        getExecution(),
        diagnoseFailedRun(),
        listCredentials(),
        testStep(),
        testFlow(),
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

    private fun testStep() = ToolImpl(
        name = "test_step",
        description = "Dry-run execution of a single Step in the current draft with mock input data to verify expressions, test API connections, and inspect real output. Completely safe; does not write to production history.",
        parameters = obj(
            mapOf(
                "step" to str,
                "inputData" to mapOf("type" to "object", "description" to "Optional mock input data object, e.g. {\"query\": \"news\"}"),
            ),
            listOf("step"),
        ),
        risk = ToolRisk.Read,
    ) { args ->
        if (flowEngine == null) return@ToolImpl ToolOutcome("Step testing engine is not available.", isError = true)
        val stepIdentifier = args["step"]?.toString().orEmpty().trim()
        val step = draft.find(stepIdentifier) ?: return@ToolImpl ToolOutcome("Step '$stepIdentifier' not found in the current draft.", isError = true)

        if (step.type.startsWith("file.delete") || step.type.startsWith("device.wipe")) {
            return@ToolImpl ToolOutcome("Step '${step.name}' (${step.type}) has destructive potential and cannot be run in dry-run mode.", isError = true)
        }

        @Suppress("UNCHECKED_CAST")
        val inputMap = (args["inputData"] as? Map<String, Any?>).orEmpty()
        val inputItems = if (inputMap.isNotEmpty()) listOf(FlowData(json = inputMap)) else emptyList()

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

    private fun listCategories() = ToolImpl(
        name = "list_categories",
        description = "Lists all node categories in KaivoFlow (Device, Logic, Transform, AI & LLMs, Phone Triggers, SaaS Apps) with descriptions and node counts.",
        parameters = obj(emptyMap()),
        risk = ToolRisk.Read,
    ) {
        val categories = StepCategory.entries.joinToString("\n") { cat ->
            val count = catalog?.offered?.count { it.category == cat } ?: 0
            "- Category '${cat.name}': \"${cat.label}\" ($count nodes available)"
        }
        ToolOutcome("Available Node Categories:\n$categories\nUse search_nodes(query, category) to search nodes within a category.")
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
        val query = args["query"]?.toString()?.trim()?.lowercase().orEmpty()
        val categoryStr = args["category"]?.toString()?.trim()
        val categoryFilter = categoryStr?.let { StepCategory.fromKey(it) }

        val offered = catalog?.offered.orEmpty()
        val filtered = offered.filter { spec ->
            val matchesCategory = categoryFilter == null || spec.category == categoryFilter
            val matchesQuery = query.isEmpty() ||
                spec.id.lowercase().contains(query) ||
                spec.title.lowercase().contains(query) ||
                spec.subtitle.lowercase().contains(query) ||
                spec.keywords.any { it.lowercase().contains(query) }
            matchesCategory && matchesQuery
        }.take(10)

        if (filtered.isEmpty()) {
            ToolOutcome("No nodes found matching query '$query'${if (categoryStr != null) " in category '$categoryStr'" else ""}. Use list_categories to see valid categories.")
        } else {
            val list = filtered.joinToString("\n") { s ->
                "- id: \"${s.id}\", title: \"${s.title}\", category: ${s.category.name}, kind: ${s.kind.name}. Summary: ${s.subtitle}"
            }
            ToolOutcome("Found matching nodes:\n$list\nCall get_node_schema(stepId) to get parameters and configuration for any node.")
        }
    }

    private fun getNodeSchema() = ToolImpl(
        name = "get_node_schema",
        description = "Retrieves the exact parameter schema, options, and output ports for a node type by its stepId. Use before configuring a step to inspect required and optional parameters.",
        parameters = obj(
            props = mapOf("stepId" to str),
            required = listOf("stepId"),
        ),
        risk = ToolRisk.Read,
    ) { args ->
        val stepId = args["stepId"]?.toString()?.trim().orEmpty()
        val spec = catalog?.spec(stepId)
        if (spec == null) {
            val suggestions = catalog?.suggest(stepId)?.joinToString(", ") { "\"$it\"" }
            val hint = if (!suggestions.isNullOrEmpty()) " Did you mean: $suggestions?" else ""
            ToolOutcome("Node type '$stepId' not found.$hint", isError = true)
        } else {
            val paramsList = spec.params.joinToString("\n") { p ->
                val opts = if (p.options.isNotEmpty()) " [Options: ${p.options.joinToString(", ") { it.value }}]" else ""
                val defaultVal = if (p.default != null) " (default: ${p.default})" else ""
                "  - ${p.key}: ${p.type}${if (p.required) " (required)" else ""}$defaultVal$opts. ${p.hint.ifEmpty { p.label }}"
            }
            val outputInfo = if (spec.outputs > 1) {
                "\nOutputs (${spec.outputs}): " + (0 until spec.outputs).joinToString(", ") { i -> "$i (${spec.outputLabels.getOrElse(i) { "out$i" }})" }
            } else ""
            ToolOutcome(
                """
                |Node Schema for '${spec.id}':
                |Title: ${spec.title}
                |Category: ${spec.category.name} (${spec.category.label})
                |Kind: ${spec.kind.name}
                |Summary: ${spec.subtitle}$outputInfo
                |Parameters:
                |$paramsList
                """.trimMargin().trim()
            )
        }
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
