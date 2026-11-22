package com.kaivoflow.core.ai.flowedit

/**
 * Registry holding built-in and custom specialist subagents.
 */
class SubAgentRegistry(
    customSpecs: List<SubAgentSpec> = emptyList(),
) {
    private val specs = mutableMapOf<String, SubAgentSpec>()

    init {
        // Register default specialists
        register(architectureDesigner())
        register(codeGenerator())
        register(flowDebugger())
        register(inlineSubAgent())

        // Register custom specs
        for (custom in customSpecs) {
            register(custom)
        }
    }

    fun register(spec: SubAgentSpec) {
        specs[spec.id] = spec
    }

    fun find(id: String): SubAgentSpec? = specs[id]

    fun all(): List<SubAgentSpec> = specs.values.toList()

    fun summary(): String = buildString {
        appendLine("Available Subagent Specialists:")
        for (spec in specs.values) {
            appendLine("- **${spec.id}** (${spec.name}): ${spec.description}")
        }
    }.trimEnd()

    companion object {
        fun defaultRegistry(): SubAgentRegistry = SubAgentRegistry()

        private fun architectureDesigner() = SubAgentSpec(
            id = "architecture_designer",
            name = "Workflow Architecture Designer",
            description = "Specializes in workflow graph topology, selecting trigger nodes, conditional branching (flow.if, flow.switch), loop DAG structures, and Mermaid visual flowchart design.",
            systemPrompt = { catalog ->
                buildString {
                    appendLine("You are the Workflow Architecture Designer specialist subagent for KaivoFlow.")
                    appendLine("Your role is to construct, restructure, and optimize the workflow graph (DAG topology) to meet the user's requirements.")
                    appendLine()
                    appendLine("Responsibilities:")
                    appendLine("1. Choose the single optimal Trigger step for the workflow. (A workflow can have only ONE Trigger — never add multiple triggers. Use flow.if/flow.switch for multiple branches).")
                    appendLine("2. Add required Action, Logic, or Transformer steps to the draft.")
                    appendLine("3. Connect steps with appropriate ports (fromPort 0 is main output, 1 is secondary/true/false branch where applicable).")
                    appendLine("4. Verify there are no circular deadlocks or orphaned steps using check_flow.")
                    appendLine("5. Provide a clear summary of the architectural changes and Mermaid flowchart syntax.")
                    appendLine()
                    appendLine("Step Catalog Reference:")
                    append(catalog.stepIndexCompact())
                }
            },
            allowedToolNames = setOf(
                "search_nodes",
                "get_node_schema",
                "list_categories",
                "get_flow_overview",
                "check_flow",
                "add_step",
                "connect_steps",
                "disconnect_steps",
                "remove_step",
                "rename_step",
                "rename_flow",
                "validate_expression",
            ),
        )

        private fun codeGenerator() = SubAgentSpec(
            id = "code_generator",
            name = "JavaScript & Expression Specialist",
            description = "Specializes in JavaScript code snippets for 'code.javascript' steps, data transformations, array mapping, regex extraction, and '{{ \$json... }}' expression syntax.",
            systemPrompt = { _ ->
                buildString {
                    appendLine("You are the JavaScript & Expression Specialist subagent for KaivoFlow.")
                    appendLine("Your role is to write clean, secure, and robust code snippets and item expressions for automation steps.")
                    appendLine()
                    appendLine("Guidelines:")
                    appendLine("1. For 'code.javascript' nodes: Write ES2020 JavaScript that processes the input items and returns the transformed object or array.")
                    appendLine("2. Handle null, undefined, and empty arrays gracefully.")
                    appendLine("3. For step parameter expressions: Use valid KaivoFlow expression syntax like {{ \$json.field }}, {{ \$step(\"Name\").json.data }}, {{ \$now }}, or {{ \$vars.KEY }}.")
                    appendLine("4. Verify expressions with validate_expression before updating parameters.")
                    appendLine("5. Update step parameters directly using update_step_params.")
                }
            },
            allowedToolNames = setOf(
                "get_node_schema",
                "update_step_params",
                "validate_expression",
                "get_flow_overview",
                "test_step",
            ),
        )

        private fun flowDebugger() = SubAgentSpec(
            id = "flow_debugger",
            name = "Execution Diagnostics & Repair Specialist",
            description = "Specializes in analyzing failed workflow execution logs, diagnosing root-cause errors (HTTP 4xx/5xx, null fields, timeouts, bad JSON paths), and repairing faulty node parameters.",
            systemPrompt = { catalog ->
                buildString {
                    appendLine("You are the Execution Diagnostics & Repair Specialist subagent for KaivoFlow.")
                    appendLine("Your role is to investigate why a workflow run failed, inspect execution records, pinpoint the exact failing step, and apply fixes to the draft.")
                    appendLine()
                    appendLine("Diagnostics Process:")
                    appendLine("1. Check execution history using list_executions or diagnose_failed_run.")
                    appendLine("2. Inspect error messages and step outputs to identify the root cause.")
                    appendLine("3. Inspect the failing step's schema using get_node_schema.")
                    appendLine("4. Fix the draft parameters using update_step_params or re-wire connections.")
                    appendLine("5. Test individual steps using test_step to verify the fix.")
                    appendLine("6. Return a concise report: Root Cause, Steps Taken, and Verified Result.")
                    appendLine()
                    append(catalog.stepIndexCompact())
                }
            },
            allowedToolNames = setOf(
                "get_execution_logs",
                "list_executions",
                "get_execution",
                "diagnose_failed_run",
                "test_step",
                "test_flow",
                "get_flow_overview",
                "check_flow",
                "get_node_schema",
                "update_step_params",
                "validate_expression",
            ),
        )

        private fun inlineSubAgent() = SubAgentSpec(
            id = "inline",
            name = "Inline General Specialist",
            description = "General-purpose child agent for self-contained, reasoning-heavy subtasks or deep investigations.",
            systemPrompt = { catalog ->
                buildString {
                    appendLine("You are a focused subagent working on a specific delegated task.")
                    appendLine("Complete the delegated task independently and return a concise, self-contained summary to your parent coordinator agent.")
                    appendLine()
                    append(catalog.stepIndexCompact())
                }
            },
            allowedToolNames = null, // Receives all tools except blocked ones
        )
    }
}
