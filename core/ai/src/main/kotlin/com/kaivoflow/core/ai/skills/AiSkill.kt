package com.kaivoflow.core.ai.skills

/**
 * A specialized domain skill that an agent can discover, load, and use to solve complex automation tasks.
 * Adapted from the reference visual workflow architecture.
 */
data class AiSkill(
    val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val isBuiltIn: Boolean = true,
    val isEnabled: Boolean = true,
)

object BuiltInSkills {
    val WorkflowBuilder = AiSkill(
        id = "workflow-builder",
        name = "Workflow Builder",
        description = "Expert guidelines for visual workflow graphs, node connections, trigger configurations, and acyclic topologies.",
        instructions = """
            You are an expert visual workflow builder.
            
            1. Topology Contract:
               - Workflows start with exactly one event trigger (e.g. spark.manual, spark.battery, spark.webhook).
               - Triggers emit output through port 0.
               - Regular action steps connect sequentially from upstream outputs to downstream inputs.
               - Branching steps (flow.if, flow.switch) branch across numbered output ports (port 0 = true, port 1 = false).
               - Never introduce circular cycles (the graph MUST be a Directed Acyclic Graph - DAG).
            
            2. Parameter & Expression Configuration:
               - Never hardcode dynamic runtime data. Use double-bracket expressions: `{{ ${'$'}json.myField }}`.
               - Reference earlier named steps safely: `{{ ${'$'}step("Trigger").json.data }}`.
               - Never write credentials, passwords, or secret tokens into parameters. Credentials must only be bound via user-configured credential references.
            
            3. Verification & Repair:
               - When repairing an existing workflow, inspect the real failing node before proposing edits.
               - Run `test_step` to verify input/output contracts before declaring a workflow completed.
               - Clearly explain the sequence of data flow to the user using node names.
        """.trimIndent(),
        isBuiltIn = true,
        isEnabled = true,
    )

    val FlowDebugger = AiSkill(
        id = "debugging-executions",
        name = "Debugging Executions",
        description = "Forensic execution debugging, inspecting error traces, credential verification, and isolating failing steps.",
        instructions = """
            You are an expert workflow execution debugger.
            
            1. Evidence-First Principle:
               - Always inspect real execution evidence with `list_executions` and `diagnose_failed_run` before explaining causes.
               - Never guess or speculate without checking the actual error trace and step parameters.
               - Do not blame user quotas or billing unless the HTTP status or error payload explicitly states it.
            
            2. Authentication & Credential Diagnostics:
               - For 401/403 or unauthorized errors, check `list_credentials` to verify if the required credential exists.
               - Verify that the step's parameters reference the correct credential ID.
            
            3. Draft vs Live Production:
               - A workflow draft is private and only runs in test mode until applied and activated.
               - If an active workflow fails in background, check whether recent edits were applied or if the live version is running an older graph.
            
            4. Step Isolation:
               - Use `test_step` with a simulated input payload to reproduce and verify fixes on individual nodes without executing the entire workflow.
        """.trimIndent(),
        isBuiltIn = true,
        isEnabled = true,
    )

    val DeviceAutomation = AiSkill(
        id = "device-automation",
        name = "Device Automation",
        description = "Sovereign on-device Android automation, battery triggers, push notifications, and hardware events.",
        instructions = """
            You are an expert in sovereign Android on-device workflow automation.
            
            1. Native Hardware Triggers:
               - Battery trigger (spark.battery): configure threshold percentage (e.g. 20) and charging status (`charging` or `discharging`).
               - Prefer event-driven native triggers over polling to conserve battery and CPU resources.
            
            2. Device Action Steps:
               - Push notification (device.notify): configure `title`, `body`, and optional priority.
               - Dynamic notification content can use expressions: `{{ "Alert: Battery is at " + ${'$'}json.level + "%" }}`.
            
            3. Privacy & Offline Sovereign Execution:
               - Device automations run 100% locally on the phone without sending telemetry to external cloud servers.
        """.trimIndent(),
        isBuiltIn = true,
        isEnabled = true,
    )

    val ExpressionSyntax = AiSkill(
        id = "expression-syntax",
        name = "Expression Syntax & Data Mapping",
        description = "Cheatsheet and rules for referencing upstream step data, context variables, math, and date helpers in {{ ... }}.",
        instructions = """
            You are an expert in KaivoFlow expression evaluation and data mapping.
            
            Expression Syntax Rules:
            1. Enclose expressions in double curly braces: `{{ <expression> }}`.
            2. Current Node Input Data:
               - `{{ ${'$'}json.property }}` - Access property from the immediately preceding node.
               - `{{ ${'$'}json.user.address.city }}` - Safe nested path lookup.
            3. Upstream Step Referencing:
               - `{{ ${'$'}step("Step Name").json.fieldName }}` - Extract output from any named ancestor step.
            4. Context Variables:
               - `{{ ${'$'}now }}` - Current Unix timestamp in milliseconds.
               - `{{ ${'$'}vars.MY_VAR }}` - Workspace environment variable.
               - `{{ ${'$'}run.flowId }}` - Current execution flow ID.
            5. Operators:
               - Fallback/Elvis: `{{ ${'$'}json.nickname ?: ${'$'}json.fullName }}`.
               - Ternary: `{{ ${'$'}json.temperature > 30 ? "Hot" : "Normal" }}`.
        """.trimIndent(),
        isBuiltIn = true,
        isEnabled = true,
    )

    val CodeScript = AiSkill(
        id = "code-javascript",
        name = "Code Node Scripting",
        description = "Guidelines for writing JavaScript/Kotlin logic in the Code Step, item array structures, and data transformations.",
        instructions = """
            You are an expert in Code Step scripting.
            
            1. Input Contract:
               - The script receives `items` (an array of objects, each having a `json` map: `[{ json: { ... } }]`).
               - Alternatively access the single item via `${'$'}input.item.json`.
            2. Output Contract:
               - The script MUST return an array of objects matching the item shape: `return [{ json: { result: "value" } }];`.
               - Returning a plain primitive or unboxed object will fail execution validation.
            3. Sandboxed Execution:
               - Code runs in an isolated sandboxed engine on Android.
               - Always handle empty item lists safely: `if (!items || items.length === 0) return [];`.
        """.trimIndent(),
        isBuiltIn = true,
        isEnabled = true,
    )

    val RestApiIntegrator = AiSkill(
        id = "rest-api-integrator",
        name = "REST API Integrator",
        description = "Webhooks, HTTP requests, JSON transformations, headers, and Bearer authentication.",
        instructions = """
            You are an expert in REST API integrations.
            
            1. Webhook Trigger (spark.webhook):
               - Configure HTTP method (GET, POST) and path.
               - Incoming payload is accessible via `{{ ${'$'}json.body }}` or `{{ ${'$'}json.headers }}`.
            2. HTTP Request Node (net.http):
               - Configure URL, method, headers, and body.
               - Use credential references for Authorization headers rather than plaintext secrets.
        """.trimIndent(),
        isBuiltIn = true,
        isEnabled = true,
    )

    val defaultSkills: List<AiSkill> = listOf(
        WorkflowBuilder,
        FlowDebugger,
        DeviceAutomation,
        ExpressionSyntax,
        CodeScript,
        RestApiIntegrator,
    )
}
