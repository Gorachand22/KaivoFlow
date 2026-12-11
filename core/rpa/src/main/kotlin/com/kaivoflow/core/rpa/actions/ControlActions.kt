package com.kaivoflow.core.rpa.actions

import com.kaivoflow.core.rpa.catalog.ActionSpec
import com.kaivoflow.core.rpa.catalog.BlockRole
import com.kaivoflow.core.rpa.catalog.OutputSpec
import com.kaivoflow.core.rpa.catalog.ParamSpec
import com.kaivoflow.core.rpa.catalog.ParamType
import com.kaivoflow.core.rpa.catalog.Summary
import com.kaivoflow.core.rpa.model.RpaError
import com.kaivoflow.core.rpa.model.RpaValue
import com.kaivoflow.core.rpa.model.asText
import com.kaivoflow.core.rpa.model.formatNumber
import com.kaivoflow.core.rpa.run.ConditionOperator
import com.kaivoflow.core.rpa.run.Conditions

/**
 * Phase 2: the **Conditionals** and **Loops** groups (plus the End every block closes with). The jumps themselves
 * are done by the run ([com.kaivoflow.core.rpa.run.RpaRun]); the bodies here only evaluate a step's values,
 * which the run and the playground's "Test" share.
 */
object ControlActions {
    const val CONDITIONALS = "Conditionals"
    const val LOOPS = "Loops"
    const val FLOW_CONTROL = "Flow control"

    // region shared parameters

    private const val FIRST_HELP = "The value to check: a %variable%, text, a number or an expression"
    private const val SECOND_HELP = "The value to compare it with"

    private fun conditionParams(operators: List<ConditionOperator>, operatorHelp: String): List<ParamSpec> = buildList {
        add(ParamSpec("FirstOperand", "First operand", ParamType.General, FIRST_HELP))
        add(ParamSpec("Operator", "Operator", ParamType.Choice, operatorHelp, default = ConditionOperator.Equal.value, options = ConditionOperator.options(operators)))
        add(ParamSpec("SecondOperand", "Second operand", ParamType.General, SECOND_HELP,
            // Only the operators this step offers (a Loop condition has no text operators).
            visibleWhen = mapOf("Operator" to ConditionOperator.withRightOperand.filter { v -> operators.any { it.value == v } }.toSet())))
        if (operators.any { it.textOnly }) add(ParamSpec("IgnoreCase", "Ignore case", ParamType.Bool, "Treat capital and small letters as the same", default = "False",
            visibleWhen = mapOf("Operator" to ConditionOperator.ignoreCaseOperators)))
    }

    /** "NewVar = 5", "Name contains 'Ann'", "List is empty". */
    private fun conditionSummary(s: Summary, left: String = "FirstOperand", right: String = "SecondOperand"): String {
        val op = runCatching { ConditionOperator.of(s["Operator"]) }.getOrDefault(ConditionOperator.Equal)
        return if (op.needsRight) "${s.p(left)} ${op.symbol} ${s.p(right)}" else "${s.p(left)} ${op.symbol}"
    }

    /** Evaluates an If / Else if / Loop condition step. */
    fun condition(ctx: ActionContext, left: String = "FirstOperand", right: String = "SecondOperand"): Boolean {
        val op = ConditionOperator.of(ctx.raw("Operator"))
        val a = Conditions.operand(ctx.raw(left), ctx.scope)
        val b = if (op.needsRight) Conditions.operand(ctx.raw(right), ctx.scope) else RpaValue.Blank
        return Conditions.test(a, op, b, ignoreCase = op.textOnly && ctx.bool("IgnoreCase"))
    }

    // endregion

    // region Conditionals

    val ifAction = action(ActionSpec(
        id = "Control.If", name = "If", group = CONDITIONALS, icon = "if", block = BlockRole.If,
        description = "Runs the actions inside it only when the condition is true.",
        params = conditionParams(ConditionOperator.conditional, "How to compare the two values"),
        summary = { s -> "If ${conditionSummary(s)} then" },
    )) { note(if (condition(this)) "The condition is true: the block runs." else "The condition is false: the block is skipped.") }

    val elseIf = action(ActionSpec(
        id = "Control.ElseIf", name = "Else if", group = CONDITIONALS, icon = "branch", block = BlockRole.ElseIf,
        description = "Inside an If: runs its actions when the earlier conditions were false and this one is true.",
        params = conditionParams(ConditionOperator.conditional, "How to compare the two values"),
        summary = { s -> "Else if ${conditionSummary(s)} then" },
    )) { note(if (condition(this)) "The condition is true." else "The condition is false.") }

    val elseAction = action(ActionSpec(
        id = "Control.Else", name = "Else", group = CONDITIONALS, icon = "split", block = BlockRole.Else,
        description = "Inside an If: runs its actions when none of the conditions above were true.",
        summary = { "Else" },
    )) { }

    val switchAction = action(ActionSpec(
        id = "Control.Switch", name = "Switch", group = CONDITIONALS, icon = "switch", block = BlockRole.Switch,
        description = "Checks one value against several cases and runs the actions of the first case that matches.",
        params = listOf(ParamSpec("ValueToCheck", "Value to check", ParamType.General, "The value the cases compare against")),
        summary = { s -> "Switch ${s.p("ValueToCheck")}" },
    )) { note("Value to check: ${Conditions.operand(raw("ValueToCheck"), scope).let { "'${it.asText()}' (${it.typeName})" }}") }

    val caseAction = action(ActionSpec(
        id = "Control.Case", name = "Case", group = CONDITIONALS, icon = "branch", block = BlockRole.Case,
        description = "Inside a Switch: runs its actions when the Switch value matches.",
        params = listOf(
            ParamSpec("Operator", "Operator", ParamType.Choice, "How to compare the Switch value", default = ConditionOperator.Equal.value, options = ConditionOperator.options(ConditionOperator.conditional)),
            ParamSpec("ValueToCompare", "Value to compare", ParamType.General, "The value to compare the Switch value with",
                visibleWhen = mapOf("Operator" to ConditionOperator.withRightOperand)),
            ParamSpec("IgnoreCase", "Ignore case", ParamType.Bool, "Treat capital and small letters as the same", default = "False",
                visibleWhen = mapOf("Operator" to ConditionOperator.ignoreCaseOperators)),
        ),
        summary = { s ->
            val op = runCatching { ConditionOperator.of(s["Operator"]) }.getOrDefault(ConditionOperator.Equal)
            if (op.needsRight) "Case ${op.symbol} ${s.p("ValueToCompare")}" else "Case ${op.symbol}"
        },
    )) { note("A case is checked against its Switch's value when the flow runs.") }

    /** Does a Case step match the Switch value? */
    fun caseMatches(ctx: ActionContext, switchValue: RpaValue): Boolean {
        val op = ConditionOperator.of(ctx.raw("Operator"))
        val b = if (op.needsRight) Conditions.operand(ctx.raw("ValueToCompare"), ctx.scope) else RpaValue.Blank
        return Conditions.test(switchValue, op, b, ignoreCase = op.textOnly && ctx.bool("IgnoreCase"))
    }

    val defaultCase = action(ActionSpec(
        id = "Control.DefaultCase", name = "Default case", group = CONDITIONALS, icon = "forward", block = BlockRole.DefaultCase,
        description = "Inside a Switch: runs its actions when no case matched.",
        summary = { "Default" },
    )) { }

    // endregion

    // region Loops

    val loop = action(ActionSpec(
        id = "Control.Loop", name = "Loop", group = LOOPS, icon = "loop", block = BlockRole.Loop,
        description = "Repeats the actions inside it while a counter goes from a start number to an end number.",
        params = listOf(
            ParamSpec("StartFrom", "Start from", ParamType.Number, "The counter's first value"),
            ParamSpec("EndTo", "End to", ParamType.Number, "The counter's last value"),
            ParamSpec("IncrementBy", "Increment by", ParamType.Number, "How much the counter changes each time (negative counts down)"),
        ),
        outputs = listOf(OutputSpec("LoopIndex", "LoopIndex", "Numeric value", "The counter's current value")),
        summary = { s -> (if ("LoopIndex" in s.step.outputsOff) "Loop" else "Loop ${s.o("LoopIndex")}") + " from ${s.p("StartFrom")} to ${s.p("EndTo")} with step ${s.p("IncrementBy")}" },
    )) {
        val r = loopRange(this)
        note("Runs ${r.count} time${if (r.count == 1L) "" else "s"}: ${r.describe()}")
    }

    /** A Loop step's counter: start, end and step. */
    data class LoopRange(val start: Double, val end: Double, val step: Double) {
        fun includes(i: Double) = if (step > 0) i <= end + EPS else i >= end - EPS
        val count: Long get() = if (!includes(start)) 0 else (kotlin.math.floor((end - start) / step + EPS).toLong() + 1)
        fun describe() = "from ${num(start)} to ${num(end)} with step ${num(step)}"
        private fun num(d: Double) = formatNumber(d)
        private companion object { const val EPS = 1e-9 }
    }

    fun loopRange(ctx: ActionContext): LoopRange {
        val step = ctx.number("IncrementBy")
        if (step == 0.0) throw RpaError.invalidInput("Increment by: the loop counter can't be increased by 0.")
        return LoopRange(ctx.number("StartFrom"), ctx.number("EndTo"), step)
    }

    val forEach = action(ActionSpec(
        id = "Control.ForEach", name = "For each", group = LOOPS, icon = "refresh", block = BlockRole.Loop,
        description = "Repeats the actions inside it once for every item of a list, row of a data table, or cell of a row.",
        params = listOf(ParamSpec("ValueToIterate", "Value to iterate", ParamType.General, "The list, data table or data row to go through")),
        outputs = listOf(OutputSpec("CurrentItem", "CurrentItem", "General value", "The item of the current round", fieldLabel = "Store into")),
        summary = { s -> "For each ${s.o("CurrentItem")} in ${s.p("ValueToIterate")}" },
    )) {
        val items = iterationItems(this)
        note("${items.size} item${if (items.size == 1) "" else "s"} to iterate")
    }

    /** What a For each walks through: a list's items, a table's rows, a row's cells. */
    fun iterationItems(ctx: ActionContext): List<RpaValue> = when (val v = ctx.value("ValueToIterate")) {
        is RpaValue.ListV -> v.items
        is RpaValue.Table -> v.rows.indices.map { v.row(it) }
        is RpaValue.Row -> v.cells
        else -> throw RpaError("InvalidIteratorTypeError", "'${ctx.raw("ValueToIterate").trim('%')}' isn't a list, data table or data row, so For each can't go through it.")
    }

    val loopCondition = action(ActionSpec(
        id = "Control.LoopCondition", name = "Loop condition", group = LOOPS, icon = "loop", block = BlockRole.Loop,
        description = "Repeats the actions inside it as long as the condition stays true.",
        params = conditionParams(ConditionOperator.relational, "How to compare the two values"),
        summary = { s -> "While ${conditionSummary(s)}" },
    )) { note(if (condition(this)) "The condition is true: the loop runs." else "The condition is false: the loop ends.") }

    val exitLoop = action(ActionSpec(
        id = "Control.ExitLoop", name = "Exit loop", group = LOOPS, icon = "close", block = BlockRole.ExitLoop,
        description = "Leaves the loop at once; the flow goes on after the loop's End.",
        summary = { "Exit loop" },
    )) { }

    val nextLoop = action(ActionSpec(
        id = "Control.NextLoop", name = "Next loop", group = LOOPS, icon = "forward", block = BlockRole.NextLoop,
        description = "Skips the rest of this round and starts the loop's next round.",
        summary = { "Next loop" },
    )) { }

    // endregion

    /** Closes a block. The designer adds it with its opener; it is also listed under Flow control. */
    val end = action(ActionSpec(
        id = "Control.End", name = "End", group = FLOW_CONTROL, icon = "stop", block = BlockRole.End,
        description = "Closes a block (If, Switch, a loop, an error block).",
        summary = { "End" },
    )) { }

    /** Actions in the Actions pane's order (End is listed with Flow control). */
    val all: List<RpaAction> = listOf(
        caseAction, defaultCase, elseAction, elseIf, ifAction, switchAction,
        exitLoop, forEach, loop, loopCondition, nextLoop,
    )
}
