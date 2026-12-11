package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.ErrorSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.model.FlowVariable
import com.kaivoflow.core.rpa.model.FlowVariables
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaFlow
import com.kaivoflow.core.rpa.model.RpaStep
import com.kaivoflow.core.rpa.model.RpaValue

/** Finds RPA flows by id (the flow store in the app, a map in tests). */
fun interface FlowLookup {
    fun find(id: String): RpaFlow?

    companion object {
        val None = FlowLookup { null }
        fun of(flows: Collection<RpaFlow>) = flows.associateBy { it.id }.let { m -> FlowLookup { m[it] } }
    }
}

/**
 * Phase 4: the **Run flow** group, its one action **Run RPA flow**: one flow on the phone runs another, passing
 * values in and getting values back. The step stores the called flow's id (and its name, for the summary), one
 * parameter per input variable ("Input.<name>") and one produced variable per output variable ("Output.<name>").
 * The run executes the called flow on its own variable scope.
 */
object RunFlowActions {
    const val GROUP = "Run flow"
    const val INPUT_PREFIX = "Input."
    const val OUTPUT_PREFIX = "Output."

    val FAILED = ErrorSpec("RunFlowError", "The flow failed", "The flow that was run stopped with an error.")

    val runRpaFlow = action(ActionSpec(
        id = "Control.RunFlow", name = "Run RPA flow", group = GROUP, icon = "play", block = BlockRole.RunFlow,
        description = "Runs another of your RPA flows on this phone. You can pass values into its input variables and get its output variables back.",
        params = listOf(
            ParamSpec("FlowId", "RPA flow", ParamType.FlowRef, "The flow to run"),
            ParamSpec("WaitToComplete", "Wait for flow to complete", ParamType.Bool,
                "On: this flow waits until the other one finishes and gets its output variables. Off: both run at the same time and the outputs are ignored.",
                default = "True"),
        ),
        errors = listOf(FAILED),
        summary = { s -> "Run the flow ${s["FlowName"].ifBlank { "(none chosen)" }}" },
    )) { note("Runs '${raw("FlowName").ifBlank { raw("FlowId") }}'.") }

    fun inputKey(v: FlowVariable) = INPUT_PREFIX + v.name
    fun outputKey(v: FlowVariable) = OUTPUT_PREFIX + v.name

    /** The variable name a step stores the called flow's output [v] in (null when switched off). */
    fun outputTarget(step: RpaStep, v: FlowVariable): String? =
        if (outputKey(v) in step.outputsOff) null else step.outputs[outputKey(v)] ?: v.shownName

    /** The called flow's inputs, evaluated in the caller and converted to each input's data type. */
    fun inputValues(ctx: ActionContext, called: RpaFlow): Map<String, RpaValue> = called.inputs.associate { v ->
        val raw = ctx.step.params[inputKey(v)].orEmpty()
        val value = when {
            raw.isNotEmpty() -> FlowVariables.convert(ctx.eval(raw), v.type, v.shownName)
            v.defaultValue.isNotEmpty() || v.optional -> FlowVariables.initialValue(v)
            else -> throw RpaError(FAILED.code, "The flow can't start: its input '${v.shownName}' needs a value.")
        }
        v.name to value
    }

    /** In the Actions pane's order. */
    val all: List<RpaAction> = listOf(runRpaFlow)
}
