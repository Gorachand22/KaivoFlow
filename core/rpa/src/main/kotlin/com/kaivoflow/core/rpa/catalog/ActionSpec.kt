package com.kaivoflow.core.rpa.catalog

import com.kaivoflow.core.rpa.model.RpaStep

/**
 * What an action looks like in the designer and its dialog: action definition. Parameters
 * appear in order; [ParamSpec.visibleWhen] hides ones that do not apply (e.g. "Row index" only when "Into
 * location" is "Before row index").
 */
data class ActionSpec(
    val id: String,
    val name: String,
    val group: String,
    val subgroup: String? = null,
    val description: String,
    val icon: String,
    val params: List<ParamSpec> = emptyList(),
    val outputs: List<OutputSpec> = emptyList(),
    val errors: List<ErrorSpec> = emptyList(),
    /** One-line summary for the step row, from the step's parameter values. */
    val summary: (Summary) -> String = { "" },
    /** How the run treats the step (block parts, jumps, waits); None for ordinary actions. */
    val block: BlockRole = BlockRole.None,
    /** False for actions that never show in the Actions pane. */
    val listed: Boolean = true,
) {
    fun param(key: String) = params.firstOrNull { it.key == key }

    /**
     * Whether the playground's "Test" means something for this action: ordinary actions (comments aside) and the
     * steps that evaluate values (conditions, Switch, loops, Wait, Run subflow).
     */
    val isTestable: Boolean get() = when (block) {
        BlockRole.None -> params.isNotEmpty() || outputs.isNotEmpty()
        BlockRole.If, BlockRole.ElseIf, BlockRole.Switch, BlockRole.Loop, BlockRole.Wait, BlockRole.RunSubflow, BlockRole.RunFlow -> true
        else -> false
    } && id != "Control.Comment"

    /** A new step with defaults filled in. */
    fun newStep(id: String, taken: Set<String>): RpaStep = RpaStep(
        id = id,
        action = this.id,
        params = params.filter { it.default != null }.associate { it.key to it.default!! },
        outputs = outputs.associate { it.key to uniqueName(it.defaultName, taken) },
    )

    companion object {
        /** NewVar, NewVar2, NewVar3… when the name is taken. */
        fun uniqueName(base: String, taken: Set<String>): String {
            if (base !in taken) return base
            var i = 2
            while ("$base$i" in taken) i++
            return "$base$i"
        }
    }
}

/**
 * How the run treats a step. Openers (If, Switch, the three loops, If safe stop requested, On block error) need a
 * matching End; branches (Else if, Else, Case, Default case) split an opener's body; Exit loop / Next loop jump
 * within the innermost loop; Region … End region groups steps; the rest are Flow control's jumps and waits.
 */
enum class BlockRole {
    None, If, ElseIf, Else, Switch, Case, DefaultCase, Loop, End, ExitLoop, NextLoop,
    SafeStop, ErrorBlock, Region, EndRegion, Label, GoTo, RunSubflow, ExitSubflow, StopFlow, Wait, RunFlow;

    val opensBlock: Boolean get() = this == If || this == Switch || this == Loop || this == SafeStop || this == ErrorBlock
    val isBranch: Boolean get() = this == ElseIf || this == Else || this == Case || this == DefaultCase
}

/** Gives a summary lambda easy access to a step's values and the visibility rules. */
class Summary(val spec: ActionSpec, val step: RpaStep) {
    operator fun get(key: String): String = step.params[key] ?: spec.param(key)?.default ?: ""
    fun out(key: String): String = step.outputs[key] ?: spec.outputs.firstOrNull { it.key == key }?.defaultName ?: key
    fun bool(key: String) = get(key).equals("true", ignoreCase = true)
    fun label(key: String): String { val p = spec.param(key) ?: return get(key); return p.options.firstOrNull { it.value == get(key) }?.label ?: get(key) }

    /** A parameter's value inside a summary sentence (drawn as quoted text and variable pills). */
    fun p(key: String): String = "${SummaryTokens.OPEN}p:$key${SummaryTokens.CLOSE}"
    /** A UI element's name inside a summary sentence (drawn like a link, as recorded steps show it). */
    fun e(key: String): String = "${SummaryTokens.OPEN}e:$key${SummaryTokens.CLOSE}"
    /** A produced variable inside a summary sentence (drawn as a variable pill). */
    fun o(key: String): String = "${SummaryTokens.OPEN}o:$key${SummaryTokens.CLOSE}"
    /** The "… and save it as OUTPUT" tail: empty when the produced variable is switched off. */
    fun store(key: String, prefix: String = " and save it as "): String = if (key in step.outputsOff) "" else prefix + o(key)
}

/** Markers summaries use for parameter values (p), produced variables (o) and element names (e); the designer draws them. */
object SummaryTokens {
    const val OPEN = '⟦'
    const val CLOSE = '⟧'
    val REGEX = Regex("⟦([poe]):([A-Za-z0-9_]+)⟧")
}

data class ParamSpec(
    val key: String,
    val label: String,
    val type: ParamType,
    val description: String = "",
    val default: String? = null,
    val optional: Boolean = false,
    val options: List<Option> = emptyList(),
    val visibleWhen: Map<String, Set<String>> = emptyMap(),
    /** Shown under an "Advanced" fold. */
    val advanced: Boolean = false,
) {
    fun isVisible(values: Map<String, String>, spec: ActionSpec): Boolean = visibleWhen.all { (k, allowed) ->
        val v = values[k] ?: spec.param(k)?.default ?: ""
        v in allowed && (spec.param(k)?.isVisible(values, spec) ?: true)
    }
}

data class Option(val value: String, val label: String)

enum class ParamType {
    /** Text with %…% parts. */
    Text,
    /** A number (or %expression%). */
    Number,
    /** Any value; a lone %expression% keeps its type (list, table…). */
    General,
    /** On/off switch. */
    Bool,
    /** One of [ParamSpec.options]. */
    Choice,
    /** Must be a variable reference (%Name%): the action changes that variable. */
    VariableRef,
    /** Grid editor for a new data table (JSON). */
    TableEditor,
    /** Filter rules editor (JSON). */
    FilterRules,
    /** Join rules editor (JSON). */
    JoinRules,
    /** One of the subflow's labels (Go to). */
    LabelRef,
    /** One of the flow's subflows (Run subflow). */
    SubflowRef,
    /** Another RPA flow (Run RPA flow). */
    FlowRef,
    /** An app installed on the phone, stored by package name (System actions). */
    AppRef,
    /** A file path (text with %…% parts); the editor adds a Browse button that picks a file on the phone. */
    FilePath,
    /** A folder path (text with %…% parts); the editor's Browse button picks a folder. */
    FolderPath,
    /** A UI element from the flow's UI elements pane, stored by id (with "<key>Name" for summaries). */
    UiElementRef,
    /** An image from the flow's Images pane, stored by id (with "<key>Name" for summaries). */
    ImageRef,
    /** Source code (a script): a multi-line monospaced editor, used as written (no %…% filling in). */
    Code,
}

data class OutputSpec(
    val key: String,
    val defaultName: String,
    val typeName: String,
    val description: String = "",
    val visibleWhen: Map<String, Set<String>> = emptyMap(),
    /** Shown as a labelled field among the parameters (For each's "Store into") instead of under "Variables produced". */
    val fieldLabel: String? = null,
)

data class ErrorSpec(val code: String, val name: String, val description: String)
