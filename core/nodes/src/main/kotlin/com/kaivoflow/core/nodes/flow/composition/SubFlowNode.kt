package com.kaivoflow.core.nodes.flow.composition

import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.engine.Values
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.OptionSource
import com.kaivoflow.core.model.ParamKind
import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.model.withKinds
import com.kaivoflow.core.nodes.resolveText
import kotlinx.collections.immutable.persistentListOf

/**
 * Runs another saved Flow as a Step and brings its items back (n8n's "Execute Workflow").
 *
 * The child Flow starts at its "When called by another Flow" trigger (or its manual trigger), receives the items, and the
 * items of its last successful Step come back here. "Once for all items" sends everything in one child run; "once per item"
 * runs the child for each item and joins the results, which is what a loop over a reusable piece needs.
 */
class SubFlowNode : StepExecutor {
    override val spec = NodeSpec(
        id = "flow.subflow",
        title = "Run another Flow",
        category = StepCategory.Logic,
        subtitle = "Reuse a Flow and bring its items back",
        iconKey = "flow",
        params = persistentListOf(
            ParamSpec("flowId", "Flow to run", ParamType.Text, required = true,
                hint = "Pick one of your saved Flows. It should start with \"When called by another Flow\"."),
            ParamSpec(
                "mode", "Run it", ParamType.Select, default = "all",
                options = persistentListOf(ParamOption("all", "Once for all items"), ParamOption("each", "Once per item")),
            ),
            ParamSpec("includeInput", "Send incoming items", ParamType.Boolean, default = true),
            ParamSpec("maxItems", "Max items to send", ParamType.Number, default = 100, advanced = true),
            ParamSpec("outputField", "Wrap result in field", ParamType.Text, advanced = true),
        ),
        keywords = persistentListOf("subflow", "sub-workflow", "execute workflow", "reuse", "call", "compose", "flow", "child"),
    ).withKinds("flowId" to ParamKind.Choice(OptionSource.Dynamic(FLOWS_LOADER), searchable = true))

    override suspend fun execute(ctx: StepContext): StepResult {
        val invoker = ctx.flowInvoker
            ?: throw StepExecutionException(ctx.step.id, ctx.step.name, "Sub-Flows are not available in this Run")
        val raw = ctx.step.params
        val flowId = ctx.resolveText(raw["flowId"], 0)
        if (flowId.isBlank()) {
            throw StepExecutionException(ctx.step.id, ctx.step.name, "choose the Flow this Step should run")
        }
        val sendItems = if (Values.asBoolean(raw["includeInput"] ?: true)) ctx.input else emptyList()
        val limit = (Values.asDouble(raw["maxItems"]) ?: 100.0).toInt().coerceIn(1, 5_000)
        val perItem = Values.asString(raw["mode"], "all") == "each"
        val result = if (perItem && sendItems.isNotEmpty()) {
            sendItems.take(limit).flatMap { item -> invoker.invoke(flowId, listOf(item), ctx.subFlowDepth + 1) }
        } else {
            invoker.invoke(flowId, sendItems.take(limit), ctx.subFlowDepth + 1)
        }
        val field = ctx.resolveText(raw["outputField"], 0)
        val out = if (field.isBlank()) result else result.map { item ->
            FlowData(json = mapOf(field to item.json), binary = item.binary, error = item.error)
        }
        ctx.log("Sub-Flow $flowId returned ${out.size} item(s)")
        return ctx.output(out)
    }

    companion object {
        /** The inspector fills this list with the person's saved Flows. */
        const val FLOWS_LOADER = "flows"
    }
}
