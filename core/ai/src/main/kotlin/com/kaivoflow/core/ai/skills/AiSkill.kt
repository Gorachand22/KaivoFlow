package com.kaivoflow.core.ai.skills

/**
 * A specialized domain skill that an agent can discover, load, and use to solve complex automation tasks.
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
    // Every fact in these skills is checked against the code by BuiltInSkillsFactsTest: Step ids, setting keys, operator
    // names, expression names and output fields. A skill that teaches a wrong name makes the assistant build broken Flows.

    val WorkflowBuilder = AiSkill(
        id = "workflow-builder",
        name = "Workflow Builder",
        description = "How to build a correct Flow: one Trigger, wiring, branches, and the build-check-test loop.",
        instructions = """
            Building a Flow, step by step.

            1. Shape
               - A Flow has exactly ONE Trigger (a `spark.*` Step). It starts the run and has no input.
               - Everything else must be reachable from the Trigger through connections, or it never runs.
               - Branch Steps send items out on numbered ports. `flow.if`: port 0 = true, port 1 = false.
                 Connect with connect_steps(from, to, fromPort).
               - Never add a Step that already exists. Read the draft first (get_flow_overview) and change Steps
                 with update_step_params; remove extras with remove_step(id).
            2. Two conditions (for example "battery low AND at home")
               - Keep ONE Trigger for the event that happens (battery low).
               - Read the other condition with an action Step (device.location), then decide with flow.if.
            3. Data between Steps
               - Most Steps replace the item with their own output. After device.location the item is
                 { location: {...} } and the battery fields are gone: read them with {{ ${'$'}step("Battery Low").first.level }}.
               - Before writing settings that read earlier data, call get_expression_data_mapping(step): it shows the
                 real fields arriving there and the exact expression for each.
            4. Finish
               - check_flow must say "No problems found."
               - test_flow runs the whole draft in the sandbox (sending Steps are simulated) and shows what every Step
                 received and returned. Fix what it shows, then summarise.
               - To test a branch, pin a Step's output with mockOutputs, e.g.
                 test_flow(mockOutputs = { "Get Location": { "location": { "latitude": 20.2961, "longitude": 85.8245 } } })
                 for "at home", and once more with other coordinates for "not at home". Every branch must be tested.
        """.trimIndent(),
    )

    val FlowDebugger = AiSkill(
        id = "debugging-executions",
        name = "Debugging Executions",
        description = "Find why a run failed from the real evidence and fix only the failing Step.",
        instructions = """
            Debugging a failed run.

            1. Evidence first: list_executions, then diagnose_failed_run(runId) or get_execution_logs(runId). Never guess.
            2. Find the first Step that failed; its error and its input explain most failures.
            3. 401/403: the credential is missing or wrong. list_credentials shows which exist; the person picks the
               credential in the Step, you never type a key.
            4. Missing field / null: the field name is wrong for the data that really arrives. Call
               get_expression_data_mapping(step) and use the exact expression it lists.
            5. Reproduce and verify with test_step(step) (it is fed the real upstream output) or test_step with inputData
               for the failing case. Then fix only that Step with update_step_params.
            6. A fix lives in the draft until the person taps Apply; a published Flow keeps running the old version.
        """.trimIndent(),
    )

    val DeviceAutomation = AiSkill(
        id = "device-automation",
        name = "Device Automation",
        description = "Phone triggers and device Steps: battery, location, notifications, and their exact settings and fields.",
        instructions = """
            Phone automation facts (exact setting keys and output fields).

            Battery trigger `spark.battery`
              - Settings: threshold (number, percent, fires below it), alsoWhenCharging (boolean).
              - Output fields: level, isCharging, temperature, timestamp.
            Current location `device.location`
              - Settings: outputField (default "location").
              - Output: { location: { available, latitude, longitude, accuracyMeters, provider, timestamp } }.
              - It replaces the item: read earlier data with ${'$'}step("Name").first.field.
            "At home" check with `flow.if` (there is no distance function; use a small box around home):
              conditions = [
                { "left": "{{ ${'$'}json.location.latitude }}",  "operator": "between", "right": 20.2950, "right2": 20.2972 },
                { "left": "{{ ${'$'}json.location.longitude }}", "operator": "between", "right": 85.8234, "right2": 85.8256 }
              ], combinator = "all". 0.0011 degrees is about 120 m. Ask the person for their home coordinates.
            Notification `device.notify`
              - mode: "notification" (uses title, body, channel = quiet | default | urgent, deepLink) or "toast" (uses text).
              - For a notification set title AND body; text is only for toast.
            Place trigger `spark.geofence` is a Trigger: use it only when arriving/leaving is the event that starts the Flow.
        """.trimIndent(),
    )

    val ExpressionSyntax = AiSkill(
        id = "expression-syntax",
        name = "Expression Syntax & Data Mapping",
        description = "Exact expression syntax: \$json, \$step, \$vars, \$now, operators and functions.",
        instructions = """
            Expressions go inside double braces: {{ <expression> }}.

            Data
              - {{ ${'$'}json.field }}            the current item (output of the Step right before).
              - {{ ${'$'}json.a.b }}              nested field.
              - {{ ${'$'}step("Step Name").first.field }}   a field from any earlier Step by its name.
              - {{ ${'$'}step("Step Name", "field") }}      the same field from every item of that Step (a list).
              - {{ ${'$'}items }}                  all items arriving at this Step.
              - {{ ${'$'}vars.KEY }}               a workspace variable.
            Time and run
              - {{ ${'$'}now }} is the current time as ISO-8601 text (UTC), e.g. 2026-11-24T10:15:00Z.
              - {{ ${'$'}today }} is today's date, e.g. 2026-11-24.
              - {{ ${'$'}run.timestamp }} is the current time in milliseconds; {{ ${'$'}run.flowId }}, {{ ${'$'}run.flowName }}.
            Operators
              - Fallback: {{ ${'$'}json.nickname ?? ${'$'}json.name }}   (?? , not ?:)
              - Conditional: {{ ${'$'}json.temp > 30 ? "Hot" : "Normal" }}
              - Text joins: {{ "Battery at " + ${'$'}json.level + "%" }}
            Functions: coalesce(a, b), toNumber(x), toString(x), isEmpty(x), length(x), keys(o), min(a, b), max(a, b).
            Check an expression with validate_expression before you put it in a setting, and get the real field names from
            get_expression_data_mapping(step).
        """.trimIndent(),
    )

    val CodeScript = AiSkill(
        id = "code-javascript",
        name = "Code Node Scripting",
        description = "The exact contract of the code.javascript Step: \$items / \$json, what to return.",
        instructions = """
            Code Step `code.javascript` runs JavaScript (ES2020) in a sandbox with no network, files or phone access.

            Settings: mode = "all" (default, runs once) or "each" (runs once per item); code = the script body.
            mode "all":
              - ${'$'}items is an array of plain objects (the item fields themselves, no "json" wrapper).
              - Return an array of plain objects, one per output item:  return ${'$'}items.map(i => ({ ...i, total: i.price * i.qty }));
            mode "each":
              - ${'$'}json (also ${'$'}item) is the current item as a plain object, ${'$'}index its position.
              - Return one plain object:  return { ...${'$'}json, upper: ${'$'}json.name.toUpperCase() };
            Both: ${'$'}vars holds workspace variables. Returning nothing passes the items through unchanged.
            Do NOT wrap results as { json: {...} }: that would create a field called "json".
            Guard against missing data:  const list = ${'$'}items || []; if (list.length === 0) return [];
            Verify with test_step(step): it runs the script on the real items that arrive there.
        """.trimIndent(),
    )

    val RestApiIntegrator = AiSkill(
        id = "rest-api-integrator",
        name = "REST API Integrator",
        description = "Webhook trigger fields and the net.http Step's exact settings.",
        instructions = """
            Webhook trigger `spark.webhook`
              - Output fields: body, headers, query, params, path, method, timestamp.
              - Read the payload with {{ ${'$'}json.body.field }}.
            HTTP request `net.http`
              - Settings: url, method, query, headers, auth, body (with bodyKind json or raw), form (bodyKind form),
                timeoutSeconds, ignoreHttpErrors, splitItems, outputField.
              - Keys and tokens go in a credential the person picks (auth = credential); never write a token in a setting.
              - A GET to a fixed address only reads; POST/PUT/DELETE act on the world and are simulated in test_step
                unless realRun is asked for.
        """.trimIndent(),
    )

    val AgentBuilder = AiSkill(
        id = "agent-builder",
        name = "Agent Builder",
        description = "Design, change, test and fix the person's AI Agents with the agent tools (not Flows).",
        instructions = """
            Use this when the person wants an AI Agent (an assistant that decides and uses tools on its own), or wants to
            change, test or fix one. A fixed sequence of steps is a Flow, not an Agent.
            Before you build
              - If the goal, the systems it touches or what starts it are unclear, ask briefly first.
              - Call list_agents. To change an existing agent, call get_agent and work on that one: never create a copy.
              - Call agent_capabilities before choosing tools.
            Instructions are the agent's core: who it is, its job, the rules it must follow, the steps it takes, and how it
            replies (length, language, tone). Write them from the person's goal and fill gaps with sensible defaults. Never
            write placeholders or one-liners. The agent's reply language is a setting of the agent, not of your chat.
            Tools: give the fewest that do the job, each with a clear useWhen. When one tool call must run several steps in
            order, build that Flow first (it can start with `spark.subflow`) and attach it as a workflow tool with its flowId.
            Skills: only for an agent with two or more separate jobs, or one long conditional procedure. One-job agents need
            none; put everything in the instructions.
            Build with create_agent (or update_agent on an existing one). Then test once with test_agent using a realistic
            message, read the answer and the tool calls, fix with update_agent and test again only if something was wrong.
            When the person reports a problem: get_agent, read its last tests, reproduce with test_agent, fix the cause with
            update_agent, confirm with one more test_agent.
            Publishing (24/7) is the person's action in the Agent Builder; tell them where, never claim it is live.
            Wrap up in two or three lines: what the agent does, its tools, how the test went, what they should do next.
        """.trimIndent(),
    )

    val defaultSkills: List<AiSkill> = listOf(
        WorkflowBuilder,
        FlowDebugger,
        DeviceAutomation,
        ExpressionSyntax,
        CodeScript,
        RestApiIntegrator,
        AgentBuilder,
    )
}
